package cl.reabill.monitor

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FlashUi(
    val file: FirmwareFile? = null,
    val error: String = "",
    val running: Boolean = false,
    val progress: Int = 0,
    val step: String = "",
    val done: Boolean = false,
    val ok: Boolean = false,
    val message: String = ""
)

data class IgtUi(val activo: Boolean = false, val listo: Boolean = false, val ok: Boolean = false, val mensaje: String = "")

data class DiagResultado(
    val serie: String, val mda: String, val modelo: String, val sensor: Int, val umbral: Int, val a: Int, val c: Int, val e: Int, val f: Int,
    val realVida: Double?, val reciente: Rendimiento.Reciente?, val sistema: Double?, val sistemaConteo: Pair<Int, Int>?, val valido: Boolean
)
data class DiagUi(val leyendo: Boolean = false, val resultado: DiagResultado? = null, val mensaje: String = "")

internal class CambioCuenta {
    var enCurso: Boolean = false
        private set

    fun iniciar(ocupado: Boolean): Boolean {
        if (enCurso || ocupado) return false
        enCurso = true
        return true
    }

    fun permiteOperacion(sesionLista: Boolean, requiereUsuario: Boolean): Boolean =
        !enCurso && sesionLista && !requiereUsuario

    fun puedeCompletar(ocupado: Boolean): Boolean = enCurso && !ocupado
    fun finalizar() { enCurso = false }
}

class MonitorViewModel(app: Application) : AndroidViewModel(app) {

    private val cambioCuenta = CambioCuenta()
    private val cambiandoCuenta: Boolean get() = cambioCuenta.enCurso
    private val usb = UsbSerialManager(app.applicationContext)
    private val store = AccountingStore(app.applicationContext)
    private val nube by lazy { Nube(app.applicationContext, mdaStore, store) }
    private var mei: ValidatorClient? = null

    private val logFile = java.io.File(app.applicationContext.filesDir, "billmon-registro.log")
    private val logWriter = java.util.concurrent.Executors.newSingleThreadExecutor()

    private val _status = MutableStateFlow(DeviceStatus())
    val status: StateFlow<DeviceStatus> = _status

    private val _log = MutableStateFlow(listOf("Listo. Conecta el billetero por USB-OTG."))
    val log: StateFlow<List<String>> = _log

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    private val _accounting = MutableStateFlow<AccountingData?>(null)
    val accounting: StateFlow<AccountingData?> = _accounting

    private val _history = MutableStateFlow<List<AccountingData>>(emptyList())
    val history: StateFlow<List<AccountingData>> = _history

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _updateMsg = MutableStateFlow("")

    val updateMsg: StateFlow<String> = _updateMsg

    private val _updateVersion = MutableStateFlow<String?>(null)
    val updateVersion: StateFlow<String?> = _updateVersion

    private val _updateProgress = MutableStateFlow(-2)
    val updateProgress: StateFlow<Int> = _updateProgress

    private val _flash = MutableStateFlow(FlashUi())
    val flash: StateFlow<FlashUi> = _flash

    private val libDir = java.io.File(app.applicationContext.filesDir, "bill-sets").apply { mkdirs() }
    private val _library = MutableStateFlow<List<FirmwareFile>>(emptyList())
    val library: StateFlow<List<FirmwareFile>> = _library

    @Volatile private var flashing = false

    private val _igt = MutableStateFlow(IgtUi())
    val igt: StateFlow<IgtUi> = _igt
    private val igtCola = kotlin.collections.ArrayDeque<FirmwareFile>()
    private var recetaActual: Receta = Recetas.IGT
    private val _diag = MutableStateFlow(DiagUi())
    val diag: StateFlow<DiagUi> = _diag

    fun interfacesPermitidas(): List<Int> = soloTaller(mei?.interfacesPermitidas(_ifaz.value.valor, _status.value.model) ?: Interfaz.VALORES)

    /** Stand-alone solo se usa en el taller: solo el admin puede elegirla (un técnico en el piso no). */
    private fun soloTaller(l: List<Int>): List<Int> = if (nube.esAdmin) l else l.filter { it != Interfaz.STAND_ALONE }

    @Volatile private var opRunning = false
    private fun beginOp(): Boolean = synchronized(this) {
        if (cambiandoCuenta || opRunning || calibrating || flashing) false else { opRunning = true; true }
    }
    private fun endOp() { opRunning = false }
    private fun ocupado() = addLog("Hay otra operación en curso: espera a que termine.")

    private fun tiempos(c: ValidatorClient) = if (c.timingNote.isEmpty()) "" else "  [${c.timingNote}]"

    init {

        _log.value = listOf("Listo. Conecta el billetero por USB-OTG.") + loadSavedLog()
        appendToFile(System.currentTimeMillis(), "──── BILLMON v$APP_VERSION iniciada ────")
        viewModelScope.launch(Dispatchers.IO) { Updater.cleanupDownloads(getApplication()) }
        checkForUpdate()
        refreshLibrary()
    }

    private suspend fun registrarCambios(client: ValidatorClient, serie: String, app: String, set: String) {
        val adv = client as? AdvanceClient ?: return
        if (serie.isBlank() || serie == "—" || DemoClient.isDemoSerial(serie)) return
        val boot = withContext(Dispatchers.IO) { adv.readBoot() }
        val cfg = adv.lastConfigBlock?.takeIf { it.size == Interfaz.BLOQUE }?.joinToString("") { "%02x".format(it) }.orEmpty()
        val est = CambiosStore.Estado(
            if (boot == "—") "" else boot, Regex("\\d{9}").find(app)?.value.orEmpty(), set.takeIf { it != "—" }.orEmpty(), _ifaz.value.valor, cfg
        )
        val ev = nube.cambios.registrar(serie, est, nube.nombre ?: nube.email) ?: return
        addLog("Cambio en el billetero $serie: ${ev.txt}")
        sincronizarPronto()
    }

    private fun refreshLibrary() {
        viewModelScope.launch(Dispatchers.IO) {
            _library.value = (libDir.listFiles() ?: emptyArray()).sortedBy { it.name.lowercase() }
                .mapNotNull { f -> try { FirmwareFile.parse(f.name, f.readBytes()).first } catch (_: Exception) { null } }
        }
    }

    fun selectFromLibrary(f: FirmwareFile) {
        if (!cambiandoCuenta && !flashing && !_flash.value.running) _flash.value = FlashUi(file = f)
    }

    fun removeFromLibrary(f: FirmwareFile) {
        if (!puede(Proc.BILLSET)) return
        viewModelScope.launch(Dispatchers.IO) {
            if (nube.esAdmin) { nube.bs.quitar(f.name); sincronizarPronto() }
            else java.io.File(libDir, f.name).delete()
            refreshLibrary()
            addLog("Bill-set quitado de la biblioteca: ${f.name}")
        }
    }

    fun checkForUpdate() {
        if (cambiandoCuenta) return
        _updateMsg.value = "Buscando actualización…"
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { Updater.checkLatest() }
            when {
                res.version == null -> {
                    addLog("No se pudo consultar actualización (${res.error}).")
                    _updateMsg.value = "No se pudo consultar: ${res.error}"
                }
                Updater.isNewer(res.version, APP_VERSION) -> {
                    _updateVersion.value = res.version
                    addLog("Hay una versión nueva: v${res.version} (tienes v$APP_VERSION).")
                    _updateMsg.value = "Hay una versión nueva: v${res.version} (tienes v$APP_VERSION)."
                }
                else -> {
                    _updateVersion.value = null
                    addLog("Estás al día (v$APP_VERSION).")
                    _updateMsg.value = "Estás al día (v$APP_VERSION)."
                }
            }
        }
    }

    fun installUpdate() {
        if (cambiandoCuenta) return
        val version = _updateVersion.value ?: return
        viewModelScope.launch {
            _updateProgress.value = -1
            addLog("Preparando actualización...")
            try {
                val reutilizada = withContext(Dispatchers.IO) {
                    Updater.downloadAndInstall(getApplication(), version) { p ->
                        _updateProgress.value = p
                    }
                }
                addLog(
                    if (reutilizada) "Descarga ya guardada: abriendo el instalador."
                    else "Descarga lista. Confirma la instalación."
                )
            } catch (e: Exception) {
                addLog("No se pudo actualizar: ${e.message}")
            } finally {
                _updateProgress.value = -2
            }
        }
    }

    fun onUsbAttached() {
        if (cambiandoCuenta || flashing) return
        if (_demo.value) stopDemo()
        usb.close(); mei = null
        _connected.value = false
        _status.value = DeviceStatus(state = "Desconectado")
        _accounting.value = null
        _history.value = emptyList()
        connect()
    }

    fun refreshConnection() {
        if (flashing || _demo.value) return
        if ((_connected.value || mei != null) && !usb.deviceFound()) onUsbDetached()
    }

    private val _kind = MutableStateFlow("")

    val kind: StateFlow<String> = _kind

    private var connectRetries = 0

    fun connect() { if (_demo.value) return; if (!exigir(Proc.LEER)) return; connectRetries = 0; doConnect() }

    fun requiereUsuario(): Boolean = nube.requiereUsuario

    private val mdaStore = MdaStore(app.applicationContext)
    private val _novedades = MutableStateFlow(Novedades.pendientes(mdaStore.versionVista(), APP_VERSION))
    val novedades: StateFlow<List<Pair<String, List<String>>>> = _novedades
    fun novedadesVistas() { mdaStore.setVersionVista(APP_VERSION); _novedades.value = emptyList() }

    data class IfazUi(
        val soportada: Boolean = false, val valor: Int? = null, val registro: IfazRegistro? = null,
        val trabajando: Boolean = false, val mensaje: String = ""
    )
    private val _ifaz = MutableStateFlow(IfazUi())
    val ifaz: StateFlow<IfazUi> = _ifaz

    data class ModoUi(val soportada: Boolean = false, val valor: Int? = null, val trabajando: Boolean = false, val mensaje: String = "", val soloLectura: Boolean = false, val experimental: Boolean = false)
    private val _modo = MutableStateFlow(ModoUi())
    val modo: StateFlow<ModoUi> = _modo

    private fun leerModo(client: ValidatorClient) {
        val b = (client as? AdvanceClient)?.lastConfigBlock
        _modo.value = if (b != null && (b.size == Interfaz.BLOQUE || b.size == Interfaz.BLOQUE_LARGO)) ModoUi(soportada = true, valor = ModoEncendido.leer(b), soloLectura = b.size != Interfaz.BLOQUE && !nube.esAdmin, experimental = b.size != Interfaz.BLOQUE) else ModoUi()
    }

    fun cambiarModo(valor: Int) {
        if (!puede(Proc.INTERFAZ)) { addLog("Cambiar el modo de encendido es del admin."); return }
        val client = mei as? AdvanceClient ?: run { addLog("Conecta un SC Advance primero."); return }
        if (valor !in ModoEncendido.VALORES) return
        if (_modo.value.soloLectura) { addLog("Este equipo usa el bloque de configuración de 1024 bytes: el cambio del modo de encendido aún no está probado."); return }
        val st = _status.value
        if (st.serial.isBlank() || st.serial == "—") { addLog("Sin número de serie: no se cambia el modo de encendido."); return }
        if (!beginOp()) { ocupado(); return }
        val antes = _modo.value.valor
        _modo.value = _modo.value.copy(trabajando = true, mensaje = "Guardando en el equipo (unos 7 s)…")
        viewModelScope.launch {
            try {
                addLog("Cambiar modo de encendido — serie ${st.serial}, modelo ${st.model}, firmware ${st.firmwareApp}, bill-set ${st.billSet}: ${ModoEncendido.nombre(antes)} → ${ModoEncendido.nombre(valor)}")
                val (ok, det) = withContext(Dispatchers.IO) { client.writeModo(valor, permitir1024 = nube.esAdmin) }
                if (ok) {
                    addLog("Modo de encendido cambiado y verificado: ${ModoEncendido.nombre(valor)}.")
                    _modo.value = ModoUi(soportada = true, valor = valor, experimental = _modo.value.experimental, mensaje = "Modo de encendido cambiado a ${ModoEncendido.nombre(valor)}. Si no ves el efecto, apaga y enciende el billetero.")
                } else {
                    addLog("No se cambió el modo de encendido: $det")
                    val (real, _) = withContext(Dispatchers.IO) { client.readModo() }
                    addLog("Modo de encendido actual del equipo: ${ModoEncendido.nombre(real)}")
                    _modo.value = ModoUi(soportada = true, valor = real, experimental = _modo.value.experimental, mensaje = "No se cambió: $det")
                }
            } catch (e: Exception) {
                addLog("Cambio de modo de encendido interrumpido: ${e.message}")
                _modo.value = _modo.value.copy(trabajando = false, mensaje = "Interrumpido: ${explicar(e)}")
            } finally { endOp(); sincronizarPronto() }
        }
    }

    private suspend fun leerInterfaz(client: ValidatorClient, serie: String) {
        if (!client.supportsInterface) { _ifaz.value = IfazUi(); return }
        val (v, det) = withContext(Dispatchers.IO) { client.readInterface() }
        if (v == null) {
            addLog("Interfaz: sin lectura. $det")
            _ifaz.value = IfazUi(soportada = true, registro = mdaStore.ifaz(serie), mensaje = "No se pudo leer la interfaz.")
            return
        }
        val previo = mdaStore.ifaz(serie)
        val nuevo = IfazRegistro.registrar(previo, v, System.currentTimeMillis(), "fuera")
        mdaStore.setIfaz(serie, nuevo)
        val volver = if (v == Interfaz.STAND_ALONE && nuevo.habitual != null) "  ·  habitual: ${Interfaz.nombre(nuevo.habitual)}" else ""
        addLog("Interfaz de $serie: ${Interfaz.nombre(v)} (valor $v)$volver")
        (client as? AdvanceClient)?.lastConfigBlock?.let { b -> addLog("Configuración del equipo (${b.size} B, para comparar): " + b.joinToString("") { "%02x".format(it) }) }
        var aviso = ""
        if (previo?.ultima != null && previo.ultima != v) {
            if (previo.hist.lastOrNull()?.origen == "app") {
                aviso = "Volvió a ${Interfaz.nombre(v)}: la dejaste en ${Interfaz.nombre(previo.ultima)} con esta app y se restableció al apagar o reconectar el billetero. Con este Software la interfaz no se conserva."
                addLog("La interfaz volvió a ${Interfaz.nombre(v)} (la dejaste en ${Interfaz.nombre(previo.ultima)}): con este Software no se conserva al apagar o reconectar el billetero.")
            } else addLog("La interfaz cambió fuera de la app: antes ${Interfaz.nombre(previo.ultima)}, ahora ${Interfaz.nombre(v)}.")
        }
        _ifaz.value = IfazUi(soportada = true, valor = v, registro = nuevo, mensaje = aviso)
    }

    fun cambiarInterfaz(valor: Int) {
        if (!puede(Proc.INTERFAZ)) { addLog("Cambiar la interfaz es del admin."); return }
        val client = mei ?: run { addLog("Conecta el equipo primero."); return }
        if (!client.supportsInterface) { addLog("Este equipo no permite cambiar la interfaz."); return }
        if (valor !in Interfaz.VALORES) return
        if (valor !in soloTaller(client.interfacesPermitidas(_ifaz.value.valor, _status.value.model) ?: Interfaz.VALORES)) {
            addLog("Ese cambio de interfaz no está probado en este equipo: no se hace."); return
        }
        val st = _status.value
        val serie = st.serial
        if (serie.isBlank() || serie == "—") { addLog("Sin número de serie: no se cambia la interfaz."); return }
        if (!beginOp()) { ocupado(); return }
        val antes = _ifaz.value.valor
        _ifaz.value = _ifaz.value.copy(trabajando = true, mensaje = "Guardando en el equipo (unos 7 s)…")
        viewModelScope.launch {
            try {
                addLog("Cambiar interfaz — serie $serie, modelo ${st.model}, firmware ${st.firmwareApp}, bill-set ${st.billSet}: " +
                    "${Interfaz.nombre(antes)} → ${Interfaz.nombre(valor)}")
                val (ok, det) = withContext(Dispatchers.IO) { client.writeInterface(valor) }
                if (ok) {
                    val reg = IfazRegistro.registrar(mdaStore.ifaz(serie), valor, System.currentTimeMillis(), "app")
                    mdaStore.setIfaz(serie, reg)
                    addLog("Interfaz cambiada y verificada: ${Interfaz.nombre(valor)} (valor $valor).")
                    hecho(Proc.INTERFAZ)
                    _ifaz.value = IfazUi(soportada = true, valor = valor, registro = reg, mensaje = "Interfaz cambiada a ${Interfaz.nombre(valor)}.")
                } else {
                    addLog("No se cambió la interfaz: $det")
                    val (real, _) = withContext(Dispatchers.IO) { client.readInterface() }
                    val reg = real?.let { IfazRegistro.registrar(mdaStore.ifaz(serie), it, System.currentTimeMillis(), "fuera").also { r -> mdaStore.setIfaz(serie, r) } }
                        ?: mdaStore.ifaz(serie)
                    addLog("Interfaz actual del equipo: ${Interfaz.nombre(real)}")
                    _ifaz.value = IfazUi(soportada = true, valor = real, registro = reg, mensaje = "No se cambió: $det")
                }
            } catch (e: Exception) {
                addLog("Cambio de interfaz interrumpido: ${e.message}")
                _ifaz.value = _ifaz.value.copy(trabajando = false, mensaje = "Interrumpido: ${explicar(e)}")
            } finally { endOp(); sincronizarPronto() }
        }
    }

    private val _nube = MutableStateFlow(NubeUi())
    val nubeUi: StateFlow<NubeUi> = _nube
    private var nubeJob: kotlinx.coroutines.Job? = null
    private var pronto: kotlinx.coroutines.Job? = null

    private val etqStore = EtqStore(app.applicationContext)
    private val _etqPend = MutableStateFlow(etqStore.pendientes())
    val etqPendientes: StateFlow<List<Etq>> = _etqPend

    private val revStore = RevStore(app.applicationContext)

    private val trabStore = TrabStore(app.applicationContext)
    private val _trabVersion = MutableStateFlow(0)

    val trabVersion: StateFlow<Int> = _trabVersion
    fun ultimoTrabajo(mda: String): Trab? = trabStore.leer(mda)
    private val _revPend = MutableStateFlow(revStore.pendientes())
    val revPendientes: StateFlow<List<Rev>> = _revPend

    private val _sesionLista = MutableStateFlow(nube.sesionLista)
    val sesionLista: StateFlow<Boolean> = _sesionLista
    private val _acceso = MutableStateFlow(if (nube.sesionLista) nube.acceso() else Acceso.NINGUNO)
    val acceso: StateFlow<Acceso> = _acceso
    private fun refrescarAcceso() {
        _acceso.value = if (_sesionLista.value && !cambiandoCuenta) nube.acceso() else Acceso.NINGUNO
    }
    private fun sesionOperativa(): Boolean = cambioCuenta.permiteOperacion(_sesionLista.value, requiereUsuario())
    fun puede(p: Proc): Boolean = sesionOperativa() && _acceso.value.puede(p)
    private fun exigir(p: Proc): Boolean {
        if (puede(p)) return true
        addLog("Sin permiso para ${p.etiqueta.lowercase()}. Inicia sesión y sincroniza con el administrador.")
        return false
    }
    private fun exigirAdmin(): Boolean {
        if (sesionOperativa() && _acceso.value.admin) return true
        addLog("Solo el administrador puede hacer esto.")
        return false
    }

    private fun hecho(p: Proc) {
        if (nube.esAdmin && nube.permisos.marcarHecho(p)) { refrescarAcceso(); sincronizarPronto() }
    }
    fun tecnicos(): List<UsuariosStore.Usu> = nube.usuarios.lista().filter { !Permisos.esAdmin(it.correo, it.rol) }
    fun procHecho(p: Proc): Boolean = p in nube.permisos.hechos()
    fun procAutorizado(correo: String, p: Proc): Boolean = nube.permisos.estaAutorizado(correo, p)
    fun autorizar(correo: String, p: Proc, si: Boolean) {
        if (!exigirAdmin()) return
        if (!p.porDefecto && si && !procHecho(p)) return
        nube.permisos.autorizar(correo, p, si); refrescarAcceso(); sincronizarPronto()
        addLog("Permisos: ${if (si) "autorizó" else "quitó"} «${p.etiqueta}» a ${nube.usuarios.nombreDe(correo) ?: correo}.")
    }

    fun billsetProbado(nombre: String): Boolean = nube.bs.probado(nombre, _status.value.model)

    fun nombreUsuario(): String? = nube.nombre
    fun quienRevisa(): String = nube.nombre ?: nube.email.takeIf { it.isNotEmpty() } ?: revStore.quien()

    class Detectado(val serie: String, val modelo: String, val tipo: String, val fw: String)

    fun detectadoDe(mda: String): Detectado? {
        val par = mdaStore.all().entries.filter { it.value == mda }.mapNotNull { e -> mdaStore.info(e.key)?.let { e.key to it } }.maxByOrNull { it.second.ts } ?: return null
        val i = par.second
        val m = i.modelo.trim().uppercase()
        val fw = Regex("\\d{9}").find(i.billSet)?.value?.takeLast(3).orEmpty()
        val tipo = when {
            fw == "255" -> "Cashflow"
            m.startsWith("SCN") -> "Advance"
            Regex("^SC\\d").containsMatchIn(m) -> "Cashflow"
            else -> ""
        }
        return Detectado(par.first, i.modelo, tipo, fw)
    }

    fun modeloDetectado(mda: String): String {
        detectadoDe(mda)?.tipo?.takeIf { it.isNotEmpty() }?.let { return it }
        val serie = mdaStore.all().entries.firstOrNull { it.value == mda }?.key ?: return ""
        return if (mdaStore.ifaz(serie) != null) "Advance" else ""
    }

    fun revisarBilletero(mda: String, d: RevDatos) {
        if (!sesionOperativa()) return
        val quien = nube.nombre ?: nube.email
        val datos = RevDatos(quien, d.cambiado, d.usado, d.calibraste, d.limpiaste, d.variant, d.pieza, d.firmware, d.modelo)
        if (!revStore.revisar(mda, datos)) return
        revStore.setQuien(quien)
        addLog("Billetero MDA $mda revisado (${if (d.cambiado) "cambiado" else "quedó el mismo"}${if (d.modelo.isNotEmpty()) ", ${d.modelo}" else ""}).")
        _revPend.value = revStore.pendientes()
        sincronizarPronto()
    }

    fun borrarPendientesParaTodos(listo: (String?) -> Unit) {
        if (!exigirAdmin()) { listo("Solo el admin puede borrar la lista."); return }
        viewModelScope.launch {
            val n = revStore.pendientes().size
            val err = withContext(Dispatchers.IO) { nube.borrarPendientesRev() }
            if (err == null) {
                _revPend.value = revStore.pendientes()
                addLog("Lista de billeteros por revisar borrada para todos ($n en este teléfono).")
                sincronizarPronto()
            } else addLog("No se pudo borrar la lista de pendientes: $err")
            listo(err)
        }
    }

    fun imprimirIntercambio(e: Etq, fecha: String) {
        if (!exigir(Proc.IMPRIMIR)) return
        if (!impresoraCompartidaLista()) return
        etiquetas.imprimirIntercambio(e, fecha) { salio ->
            if (salio && etqStore.marcarImpresa(e.id)) {
                addLog("Intercambio ${e.a} ⇄ ${e.b}: etiquetas impresas.")
                _etqPend.value = etqStore.pendientes()
                sincronizarPronto()
            }
        }
    }

    private fun nubeEstado(trabajando: Boolean = false, mensaje: String = _nube.value.mensaje) {
        _nube.value = NubeUi(nube.disponible, nube.email, nube.ultima, trabajando, mensaje, nube.nombre.orEmpty())
    }

    private val cfgStore = CfgStore(app.applicationContext)

    private fun publicarConfig(oficial: Boolean = false) {
        if (!nube.esAdmin || !sesionOperativa()) return
        val v = org.json.JSONObject().put("etq", etiquetas.compartida()).put("tema", if (cl.reabill.monitor.ui.theme.Acta.premium) "premium" else "clasico")
        if (oficial) { cfgStore.put(v, maxOf(System.currentTimeMillis(), cfgStore.ts() + 1)); cfgStore.marcarSembrado(); sincronizarPronto() }
        else if (cfgStore.actualizarSiCambio(v)) sincronizarPronto()
    }

    private fun aplicarConfig() {
        if (nube.esAdmin && !cfgStore.sembrado()) return
        val v = cfgStore.valor() ?: return
        v.optJSONObject("etq")?.let { etiquetas.aplicarCompartida(it) }
        val premium = v.optString("tema") == "premium"
        if (v.has("tema") && premium != cl.reabill.monitor.ui.theme.Acta.premium) cl.reabill.monitor.ui.theme.Tema.guardar(getApplication(), premium)
    }

    private fun prepararRegistro() {
        try {
            if (requiereUsuario()) return
            val correo = nube.email.trim().lowercase()
            if (correo.isEmpty()) return
            vaciarRegistro()
            val lineas = if (logFile.exists()) logFile.readLines() else return
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            val ahora = System.currentTimeMillis()
            val desde = fmt.format(java.util.Date(ahora - 2 * 86_400_000L))
            val porDia = lineas.filter { it.length > 20 && it[10] == ' ' }.groupBy { it.substring(0, 10) }.filterKeys { it >= desde }
            for ((dia, ls) in porDia) {
                val arr = org.json.JSONArray()
                ls.takeLast(500).forEach { arr.put(it.replace('\t', ' ').take(300)) }
                val v = org.json.JSONObject().put("correo", correo).put("nombre", nube.nombre ?: "").put("tel", android.os.Build.MODEL ?: "")
                    .put("ver", APP_VERSION).put("dia", dia).put("lineas", arr)
                nube.registros.actualizar("$correo:$dia", v, ahora)
            }
            nube.registros.purgar(fmt.format(java.util.Date(ahora - 7 * 86_400_000L)))
        } catch (e: Exception) { aviso("preparar registro", e) }
    }

    private fun refrescarDesdeNube() {
        aplicarConfig()
        refrescarAcceso()
        refreshLibrary()
        nubeEstado(_nube.value.trabajando)
        _trabVersion.value++
        _etqPend.value = etqStore.pendientes()
        _revPend.value = revStore.pendientes()
        _mdaMap.value = mdaStore.all()
        if (!weeklySample) _weekly.value = mdaStore.weekly()
        val s = _status.value.serial
        if (s.isNotBlank() && s != "—") {
            _history.value = store.history(s)
            val reg = mdaStore.ifaz(s)
            if (reg != null && _ifaz.value.soportada) _ifaz.value = _ifaz.value.copy(registro = reg)
        }
    }

    fun sincronizarAhora(manual: Boolean = true) {
        if (cambiandoCuenta) return
        if (!nube.disponible || nube.email.isEmpty()) { if (manual) nubeEstado(false, "Conecta una cuenta primero."); return }
        if (_nube.value.trabajando) return
        nubeEstado(true, "Sincronizando…")
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { prepararRegistro(); nube.sincronizar() }
            if (requiereUsuario()) _sesionLista.value = false
            if (r.ok) _sesionLista.value = nube.sesionLista
            if (r.ok || r.huboCambios) refrescarDesdeNube() else refrescarAcceso()
            if (r.ok && nube.esAdmin) {

                if (!cfgStore.sembrado()) publicarConfig(oficial = true)
                else if (cfgStore.valor()?.optJSONObject("etq")?.has("addr") != true) publicarConfig()
            }
            if (r.ok) subirTramas()
            if (r.ok) aplicarConfig()
            if (r.ok) { if (manual || r.subidos > 0 || r.bajados > 0) addLog("Datos compartidos: ${r.mensaje}") }
            else addLog("Datos compartidos: ${r.mensaje}")
            nubeEstado(false, if (r.ok && !_sesionLista.value) "El administrador debe publicar la configuración compartida." else r.mensaje)
            if (_sesionLista.value && !puede(Proc.LEER) && _connected.value && !opRunning && !calibrating && !flashing) disconnect()
        }
    }

    private fun sincronizarPronto() {
        if (!nube.disponible || nube.email.isEmpty()) return
        pronto?.cancel()
        pronto = viewModelScope.launch { delay(4000); sincronizarAhora(false) }
    }

    private fun iniciarNube() {
        if (!nube.disponible || nube.email.isEmpty() || nubeJob?.isActive == true) return
        nubeJob = viewModelScope.launch {
            delay(3000)
            while (true) { sincronizarAhora(false); delay(180_000) }
        }
    }

    private var preferenciasAbiertas = false
    fun preferenciasBloqueadas(): Boolean = nube.disponible && !preferenciasAbiertas

    fun usuariosLista(): List<UsuariosStore.Usu> = nube.usuarios.lista()
    fun correoActual(): String = nube.email.takeIf { !it.equals(Permisos.CUENTA_COMPARTIDA, true) }.orEmpty()

    private fun operacionCuentaEnCurso(): Boolean = _nube.value.trabajando || opRunning || calibrating ||
        flashing || _flash.value.running || _igt.value.activo || etiquetas.print.value.printing

    fun entrarComo(correo: String, clave: String, listo: (String?) -> Unit) {
        if (cambiandoCuenta || operacionCuentaEnCurso()) {
            listo("Espera a que termine la operación en curso."); return
        }
        if (!nube.disponible) { listo("Esta versión no trae la conexión a la nube."); return }
        if (correo.isBlank() || clave.isEmpty()) { listo("Elige quién eres y escribe la clave."); return }
        if (correo.trim().equals(Permisos.CUENTA_COMPARTIDA, true)) { listo("Esa cuenta ya no se usa: entra con tu propio usuario."); return }

        if (correo.trim().equals(nube.email, true) && !requiereUsuario()) { desbloquearPreferencias(clave, listo); return }
        val correoAnterior = nube.email
        if (!cambioCuenta.iniciar(operacionCuentaEnCurso())) {
            listo("Espera a que termine la operación en curso."); return
        }
        refrescarAcceso()
        viewModelScope.launch {
            try {
                val err = try {
                    withContext(Dispatchers.IO) { nube.probarCuenta(correo, clave) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "No se pudo comprobar la cuenta. Inténtalo nuevamente."
                }
                if (err != null) { listo(err); return@launch }

                if (!cambioCuenta.puedeCompletar(operacionCuentaEnCurso()) || !correoAnterior.equals(nube.email, true)) {
                    listo("La sesión o la operación en curso cambió. Espera a que termine y vuelve a ingresar.")
                    return@launch
                }
                if (_demo.value) stopDemo()
                disconnect()
                etiquetas.labelStopScan()
                etiquetas.labelDisconnect()
                nubeJob?.cancel(); nubeJob = null; pronto?.cancel()
                _sesionLista.value = false
                nube.cambiarUsuario(correo, clave)
                preferenciasAbiertas = true
                nubeEstado(false, "Cuenta conectada. Preparando datos y configuración…")
                addLog("Datos compartidos: entró ${nube.nombre ?: correo.trim()}.")
                cambioCuenta.finalizar()
                sincronizarAhora(true)
                iniciarNube()
                listo(null)
            } finally {
                cambioCuenta.finalizar()
                refrescarAcceso()
            }
        }
    }

    fun desbloquearPreferencias(clave: String, listo: (String?) -> Unit) {
        if (nube.claveCoincide(clave)) { preferenciasAbiertas = true; listo(null); return }
        val correo = nube.email
        viewModelScope.launch {
            val err = withContext(Dispatchers.IO) { nube.probarCuenta(correo, clave) }
            if (!correo.equals(nube.email, true)) { listo("La sesión cambió. Vuelve a intentarlo."); return@launch }
            if (err == null) {
                nube.guardarCuenta(correo, clave)
                addLog("Datos compartidos: la clave de la cuenta cambió; se guardó la nueva.")
                preferenciasAbiertas = true
            }
            listo(err?.let { if (it.startsWith("Sin conexión")) "Clave incorrecta (o sin internet para comprobar una clave nueva)." else "Clave incorrecta." })
        }
    }

    fun cambiarTema(premium: Boolean, clave: String, listo: (String?) -> Unit) {
        if (!exigirAdmin()) { listo("Solo el administrador puede cambiar el tema."); return }
        if (nube.email.isEmpty()) { listo("Conecta la cuenta compartida para poder cambiar el tema."); return }
        desbloquearPreferencias(clave) { err ->
            if (err == null) {
                if (!exigirAdmin()) { listo("La sesión de administrador cambió."); return@desbloquearPreferencias }
                cl.reabill.monitor.ui.theme.Tema.guardar(getApplication(), premium)
                addLog("Tema ${if (premium) "Premium" else "clásico"} activado.")
                publicarConfig()
            }
            listo(err)
        }
    }

    fun nubeDesconectar() {
        if (cambiandoCuenta || operacionCuentaEnCurso()) {
            addLog("Espera a que termine la operación antes de salir."); return
        }
        if (_demo.value) stopDemo()
        disconnect()
        etiquetas.labelStopScan()
        etiquetas.labelDisconnect()
        _sesionLista.value = false
        nubeJob?.cancel(); nubeJob = null; pronto?.cancel()
        nube.quitarCuenta()
        refrescarAcceso()
        addLog("Datos compartidos: cuenta desconectada (los datos del teléfono se conservan).")
        nubeEstado(false, "Sin cuenta conectada.")
    }

    class MdaFila(val mda: String, val serie: String, val lectura: AccountingData?)

    fun listaMaquinas(): List<MdaFila> =
        _mdaMap.value.filterKeys { !DemoClient.isDemoSerial(it) || _demo.value }
            .map { (serie, mda) -> MdaFila(Mda.norm(mda) ?: mda, serie, store.history(serie).firstOrNull { it.inserted > 0 }) }
            .sortedWith(compareBy({ it.mda }, { it.serie }))

    class MdaHit(val serie: String, val info: MdaStore.Info?, val lectura: AccountingData?)

    fun buscarMda(texto: String): List<MdaHit> {
        val n = Mda.norm(texto)?.takeIf { Mda.valido(it) } ?: return emptyList()
        return _mdaMap.value.filter { Mda.norm(it.value) == n }.keys.sorted().map { s ->
            MdaHit(s, mdaStore.info(s), store.history(s).firstOrNull { it.inserted > 0 })
        }
    }

    private val _mdaMap = MutableStateFlow<Map<String, String>>(mdaStore.all())

    val mdaMap: StateFlow<Map<String, String>> = _mdaMap
    private val _weekly = MutableStateFlow<WeeklyData?>(mdaStore.weekly())

    val weekly: StateFlow<WeeklyData?> = _weekly
    private var weeklySample = false

    class CambioUi(val mda: String, val serieNueva: String, val modeloNuevo: String, val fwNuevo: String, val serieAnt: String?, val modeloAnt: String, val fwAnt: String)
    private val _cambio = MutableStateFlow<CambioUi?>(null)
    val cambio: StateFlow<CambioUi?> = _cambio

    private fun armarCambio(mda: String, serie: String): CambioUi {
        fun fw3(b: String?) = Regex("\\d{9}").find(b.orEmpty())?.value?.takeLast(3).orEmpty()
        val st = _status.value
        val otras = mdaStore.all().filter { it.value == mda && it.key != serie }.keys
        val ant = otras.mapNotNull { s -> mdaStore.info(s)?.let { s to it } }.maxByOrNull { it.second.ts }?.first ?: otras.firstOrNull()
        val iN = mdaStore.info(serie); val iA = ant?.let { mdaStore.info(it) }
        return CambioUi(
            mda, serie, st.model.takeIf { it.isNotBlank() && it != "—" } ?: iN?.modelo.orEmpty(), fw3(st.billSet.takeIf { it.isNotBlank() && it != "—" } ?: iN?.billSet),
            ant, iA?.modelo.orEmpty(), fw3(iA?.billSet)
        )
    }

    fun abrirCambio() {
        val serie = _status.value.serial
        val mda = mdaStore.mda(serie)
        if (serie.isBlank() || serie == "—" || mda.isNullOrBlank()) { addLog("Asigna primero el N° de máquina para registrar un cambio de billetero."); return }
        _cambio.value = armarCambio(mda, serie)
    }

    fun cerrarCambio() { _cambio.value = null }

    fun registrarCambio(usado: Boolean) {
        val c = _cambio.value ?: return
        if (!sesionOperativa()) return
        val quien = nube.nombre ?: nube.email
        mdaStore.all().filter { it.value == c.mda && it.key != c.serieNueva }.keys.forEach { mdaStore.setMda(it, null) }
        _mdaMap.value = mdaStore.all()
        val tipo = detectadoDe(c.mda)?.tipo.orEmpty()
        revStore.cambio(c.mda, quien, usado, c.fwNuevo, tipo, c.serieNueva, c.serieAnt.orEmpty())
        revStore.setQuien(quien)
        _revPend.value = revStore.pendientes()
        addLog("Cambio de billetero en MDA ${c.mda}: ${c.serieAnt ?: "sin billetero anterior"} → ${c.serieNueva} (${if (usado) "usado" else "nuevo"}).")
        _cambio.value = null
        sincronizarPronto()
    }

    fun setMda(texto: String) {
        if (!exigir(Proc.LEER)) return
        val serie = _status.value.serial
        if (serie.isBlank() || serie == "—") { addLog("Sin serie del equipo: no se puede guardar el N° de máquina."); return }
        val n = Mda.norm(texto)
        if (texto.isNotBlank() && !Mda.valido(n)) { addLog("N° de máquina inválido: tiene 6 dígitos y empieza con 10."); return }
        mdaStore.setMda(serie, n)
        _mdaMap.value = mdaStore.all()
        addLog(if (n == null) "N° de máquina quitado." else "N° de máquina guardado: $n (serie $serie).")
        if (n != null && mdaStore.all().any { it.value == n && it.key != serie }) _cambio.value = armarCambio(n, serie)
        sincronizarPronto()
    }

    fun importWeekly(uri: android.net.Uri) {
        if (!exigirAdmin()) return
        viewModelScope.launch {
            try {
                val w = withContext(Dispatchers.IO) {
                    val bytes = getApplication<Application>().contentResolver.openInputStream(uri)
                        ?.use { it.readBytes() } ?: throw IllegalStateException("no se pudo leer el archivo")
                    if (bytes.size > 20_000_000) throw IllegalStateException("el archivo es demasiado grande")
                    WeeklyImport.parse(String(bytes, Charsets.UTF_8))
                }
                mdaStore.setWeekly(w)
                _weekly.value = w
                weeklySample = false
                addLog("Reporte semanal importado: semana ${w.fecha.ifEmpty { "sin fecha" }}, ${w.datos.size} máquinas.")
                sincronizarPronto()
            } catch (e: Exception) {
                addLog("No se pudo importar el reporte semanal: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    data class OcrUi(
        val running: Boolean = false, val candidates: List<String> = emptyList(), val message: String = "", val id: Int = 0,
        val test: Boolean = false, val raw: String = "",
        val photo: android.graphics.Bitmap? = null, val boxes: Map<String, android.graphics.RectF> = emptyMap()
    )
    private val _ocr = MutableStateFlow(OcrUi())
    val ocr: StateFlow<OcrUi> = _ocr

    private class Res(val cands: List<String>?, val raw: String, val photo: android.graphics.Bitmap?, val boxes: Map<String, android.graphics.RectF>)

    private fun cargarFoto(uri: android.net.Uri): android.graphics.Bitmap {
        val cr = getApplication<Application>().contentResolver
        fun abrir() = cr.openInputStream(uri) ?: throw IllegalStateException("No se pudo abrir la foto")
        val b = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        abrir().use { android.graphics.BitmapFactory.decodeStream(it, null, b) }
        var muestra = 1
        while (maxOf(b.outWidth, b.outHeight) / muestra > 2400) muestra *= 2
        val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = muestra }
        val bmp = abrir().use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
            ?: throw IllegalStateException("Foto ilegible")
        val grados = try {
            abrir().use {
                when (android.media.ExifInterface(it).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        } catch (_: Exception) { 0f }
        if (grados == 0f) return bmp
        val m = android.graphics.Matrix().apply { postRotate(grados) }
        return android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    fun clearOcr() { _ocr.update { OcrUi(id = it.id) } }

    fun ocrVisor(n: String?, mensaje: String = "") {
        if (n != null) addLog("Número leído con la cámara: $n")
        _ocr.update { OcrUi(candidates = if (n == null) emptyList() else listOf(n), message = if (n == null) mensaje else "", id = it.id + 1) }
    }

    fun existeMaquina(mda: String): Boolean = nube.maquinas.cantidad() > 0 && nube.maquinas.de(mda) != null

    fun recognizeMda(uri: android.net.Uri, test: Boolean = false) {
        if (cambiandoCuenta) return
        _ocr.update { OcrUi(running = true, message = "Leyendo la foto…", id = it.id, test = test) }
        viewModelScope.launch {
            val res = try {
                withContext(Dispatchers.IO) {
                    val bmp = cargarFoto(uri)
                    val img = com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0)
                    val rec = com.google.mlkit.vision.text.TextRecognition.getClient(
                        com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS)
                    try {
                        val t = com.google.android.gms.tasks.Tasks.await(rec.process(img))
                        val ls = t.textBlocks.flatMap { b -> b.lines }
                        val lineas = ls.map { l -> l.text to (l.boundingBox?.height() ?: 0) }
                        val cands = MdaOcr.candidatos(lineas)
                        val cajas = HashMap<String, android.graphics.RectF>()
                        cands.forEach { c ->
                            val l = ls.firstOrNull { l ->
                                Regex("(?<!\\d)\\d{3,7}(?!\\d)").findAll(l.text.replace(Regex("(?<=\\d) (?=\\d)"), ""))
                                    .any { m -> Mda.norm(m.value) == c } && l.boundingBox != null
                            }
                            l?.boundingBox?.let { cajas[c] = android.graphics.RectF(it) }
                        }
                        Res(cands, t.text, bmp, cajas)
                    } finally { rec.close() }
                }
            } catch (e: Exception) { Res(null, e.message ?: e.javaClass.simpleName, null, emptyMap()) }
            if (!test) try { java.io.File(getApplication<Application>().cacheDir, "fotos").deleteRecursively() } catch (e: Exception) { aviso("borrar fotos", e) }
            val cands = res.cands; val crudo = res.raw
            if (cands == null) {
                addLog("No se pudo leer la foto: $crudo")
                _ocr.update { OcrUi(message = "No se pudo leer la foto.", id = it.id + 1, test = test, raw = crudo) }
            } else if (cands.isEmpty()) {
                addLog("Foto sin números reconocibles. Texto visto: ${crudo.replace('\n', ' ').take(80)}")
                _ocr.update { OcrUi(message = "No encontré un número en la foto.", id = it.id + 1, test = test, raw = crudo.replace('\n', ' ').take(120)) }
            } else {
                addLog("Número leído en la foto: ${cands.joinToString(", ")}")
                _ocr.update { OcrUi(candidates = cands, id = it.id + 1, test = test, raw = crudo.replace('\n', ' ').take(120), photo = res.photo, boxes = res.boxes) }
            }
        }
    }

    private val _demo = MutableStateFlow(false)
    val demo: StateFlow<Boolean> = _demo

    fun startDemo() {
        if (!exigirAdmin()) return
        if (_demo.value || _connected.value || flashing || opRunning) {
            addLog("Para usar el demo, desconecta el billetero real."); return
        }
        _demo.value = true

        weeklySample = _weekly.value == null
        if (weeklySample) _weekly.value = WeeklyData("21/10/2026", mapOf("100500" to 0.984))
        mdaStore.setMda(DemoClient.SERIAL, "100500")
        _mdaMap.value = mdaStore.all()
        mei = DemoClient()
        _kind.value = FirmwareFile.KIND_SC83
        _connected.value = true
        addLog("Modo demo: billetero simulado (no es un equipo real).")
        readAll()
    }

    fun stopDemo() {
        if (!_demo.value) return
        _demo.value = false
        mei = null
        _connected.value = false
        _kind.value = ""
        _ifaz.value = IfazUi()
        _status.value = DeviceStatus(state = "Desconectado")
        _accounting.value = null
        _history.value = emptyList()
        store.clear(DemoClient.SERIAL)
        mdaStore.removeIfaz(DemoClient.SERIAL)
        mdaStore.setMda(DemoClient.SERIAL, null)
        _mdaMap.value = mdaStore.all()
        if (weeklySample) _weekly.value = null
        weeklySample = false
        addLog("Modo demo terminado.")
    }

    private fun doConnect() {
        if (!puede(Proc.LEER)) return
        usb.requestPermission { granted ->
            if (!puede(Proc.LEER)) return@requestPermission
            if (!granted) {
                addLog("Permiso USB denegado o sin billetero MEI.")

                val vistos = usb.listAllDevices().filter { !it.startsWith(" ") }
                addLog("USB visto por el teléfono: " + (if (vistos.isEmpty()) "ningún dispositivo" else vistos.joinToString(" | ")))
                if (!usb.deviceFound() && connectRetries < 3 && !flashing) {
                    connectRetries++
                    viewModelScope.launch { delay(1500); if (!_connected.value && !flashing) doConnect() }
                }
                return@requestPermission
            }
            try {
                usb.open()
                val advance = usb.productId() == UsbSerialManager.ADVANCE_PID
                mei = if (advance) AdvanceClient(usb) else MeiClient(usb)
                _kind.value = if (advance) FirmwareFile.KIND_ADVANCE else FirmwareFile.KIND_SC83
                _connected.value = true
                if (!flashing) traza.abrirSesion("BILLMON v$APP_VERSION · usuario ${nube.nombre ?: nube.email} · PID ${"%04X".format(usb.productId())}")
                addLog("Conectado al billetero." + if (advance) " (SC Advance)" else "")
                readAll()
            } catch (e: Exception) {
                addLog("Error al conectar: ${e.message}")
            }
        }
    }

    fun disconnect() {
        usb.close()
        mei = null
        _connected.value = false
        _status.value = DeviceStatus(state = "Desconectado")
        _accounting.value = null
        _history.value = emptyList()
        addLog("Desconectado.")
        traza.cerrarSesion()
    }

    fun logUsbEvent(msg: String) = addLog(msg)

    fun onUsbDetached() {
        if (flashing || _demo.value) return
        if (_connected.value || mei != null) {
            usb.close(); mei = null
            _connected.value = false
            _status.value = DeviceStatus(state = "Desconectado")
            _accounting.value = null
            _history.value = emptyList()
            addLog("Cable desconectado.")
            traza.cerrarSesion()
        }
    }

    private fun readAll() {
        val client = mei ?: return
        _ifaz.value = IfazUi()
        _modo.value = ModoUi()
        _falla.value = ""
        opRunning = true
        viewModelScope.launch {
            _busy.value = true
            try {
                val t0 = System.nanoTime()
                addLog("Leyendo identidad...")
                val id = withContext(Dispatchers.IO) { client.readIdentity() }
                _status.value = id
                if (id.connected) {
                    addLog("Equipo: ${id.model}  serie ${id.serial}" + tiempos(client))
                    traza.etiquetar(id.model, id.serial)
                    _history.value = withContext(Dispatchers.IO) { store.history(id.serial) }
                } else {

                    addLog("USB: " + usb.listAllDevices().joinToString(" | ") { it.trim() })
                    addLog("Sin respuesta a identidad. Crudo: ${id.raw}")
                    return@launch
                }

                addLog("Leyendo variante y firmware...")
                val (app, set, setRaw) = withContext(Dispatchers.IO) { client.readFirmware() }
                _status.value = _status.value.copy(firmwareApp = app, billSet = set)
                addLog("Firmware app: $app   bill-set: $set" + tiempos(client))
                if (setRaw.isNotEmpty()) addLog("Crudo de lectura: $setRaw")
                if (!DemoClient.isDemoSerial(id.serial)) mdaStore.setInfo(id.serial, id.model, app, set)
                try { leerInterfaz(client, id.serial) } catch (e: Exception) { addLog("Interfaz: error al leer (${e.message})") }
                try { leerModo(client) } catch (e: Exception) { addLog("Modo de encendido: error al leer (${e.message})") }
                try { registrarCambios(client, id.serial, app, set) } catch (e: Exception) { addLog("Cambios del billetero: error (${e.message})") }
                try { leerEstado(client) } catch (e: Exception) { addLog("Estado del billetero: error (${e.message})") }

                delay(300)

                if (fetchAccounting(client, saveSnapshot = true))
                    addLog("Lectura completa en ${"%.1f".format((System.nanoTime() - t0) / 1e9)} s")
            } catch (e: Exception) {
                addLog("Lectura interrumpida: ${e.message}")
            } finally {
                _busy.value = false
                endOp()
                if (!DemoClient.isDemoSerial(_status.value.serial)) sincronizarPronto()
                diagnosticoAutomatico()
            }
        }
    }

    fun readFirmware() {
        if (!exigir(Proc.LEER)) return
        val client = mei ?: run { addLog("Conecta el equipo primero."); return }
        if (!beginOp()) { ocupado(); return }
        viewModelScope.launch {
            try {
                addLog("Leyendo firmware...")
                val (app, set, setRaw) = withContext(Dispatchers.IO) { client.readFirmware() }
                _status.value = _status.value.copy(firmwareApp = app, billSet = set)
                addLog("Firmware app: $app   bill-set: $set" + tiempos(client))
                if (setRaw.isNotEmpty()) addLog("Crudo de lectura: $setRaw")
            } catch (e: Exception) {
                addLog("Lectura interrumpida: ${e.message}")
            } finally { endOp() }
        }
    }

    fun readAccounting(saveSnapshot: Boolean = true) {
        if (!exigir(Proc.LEER)) return
        val client = mei ?: run { addLog("Conecta el equipo primero."); return }
        if (!beginOp()) { ocupado(); return }
        viewModelScope.launch {
            _busy.value = true
            try {
                fetchAccounting(client, saveSnapshot)
            } catch (e: Exception) {
                addLog("Lectura interrumpida: ${e.message}")
            } finally {
                _busy.value = false
                endOp()
            }
        }
    }

    private suspend fun fetchAccounting(client: ValidatorClient, saveSnapshot: Boolean): Boolean {
        addLog("Leyendo contabilidad...")
        val (data, dbg) = withContext(Dispatchers.IO) { client.readAccounting() }
        if (data == null) {
            addLog("Contabilidad: sin respuesta. $dbg")
            return false
        }
        _accounting.value = data
        val serial = _status.value.serial
        var nota = ""
        if (saveSnapshot) {
            val igual = withContext(Dispatchers.IO) { saveIfChanged(serial, data) }
            _history.value = withContext(Dispatchers.IO) { store.history(serial) }
            if (igual) nota = " (igual que la última lectura guardada)"
        }
        addLog("Contabilidad: aceptados ${data.accepted}, rechazados ${data.rejected}, " +
                "tasa ${"%.1f".format(data.rate)}%$nota" + tiempos(client))
        if (dbg.isNotEmpty()) addLog("Contabilidad recuperada tras reiniciar la comunicación:$dbg")

        if (client.lastDetail.isNotEmpty() && client.lastDetail != lastDetail) {
            lastDetail = client.lastDetail
            addLog(client.lastDetail)
        }
        return true
    }

    private fun saveIfChanged(serial: String, data: AccountingData): Boolean {
        val last = store.history(serial).firstOrNull()
        val igual = last != null && last.copy(timestamp = 0) == data.copy(timestamp = 0)
        if (!igual) store.save(serial, data)
        return igual
    }

    fun resetAccounting() {
        if (!puede(Proc.BORRAR)) { addLog("Borrar la contabilidad es del admin."); return }
        val client = mei ?: run { addLog("Conecta el equipo primero."); return }
        if (!client.supportsReset) {
            addLog("Borrar contabilidad no está disponible para este equipo.")
            return
        }
        if (!beginOp()) { ocupado(); return }
        viewModelScope.launch {
          try {
            addLog("Guardando estado previo y borrando contabilidad...")

            val (prev, dbg) = withContext(Dispatchers.IO) { client.readAccounting() }
            if (prev == null) {
                addLog("Contabilidad: sin respuesta al leer el estado previo; no se borró nada. $dbg")
                return@launch
            }
            if (client is AdvanceClient) {
                val sn = _status.value.serial
                if (!client.lastReadComplete) {
                    addLog("Contabilidad incompleta (falta algún bloque o la suma no cuadra); no se borró nada.")
                    return@launch
                }
                if (sn.isBlank() || sn == "—") {
                    addLog("Sin número de serie del equipo para guardar la copia; no se borró nada.")
                    return@launch
                }
                addLog(client.lastDetail)
            }
            val ya = withContext(Dispatchers.IO) { saveIfChanged(_status.value.serial, prev) }
            _history.value = withContext(Dispatchers.IO) { store.history(_status.value.serial) }
            addLog("Estado previo guardado: aceptados ${prev.accepted}, rechazados ${prev.rejected}" +
                    if (ya) " (ya estaba en el historial)" else "")
            val ok = withContext(Dispatchers.IO) { client.resetAccounting() }
            if (client is AdvanceClient && client.lastResetNote.isNotEmpty()) addLog("Detalle del borrado: ${client.lastResetNote}")
            addLog(if (ok) "Contabilidad borrada." else "Reset: sin confirmación.")
            if (ok) hecho(Proc.BORRAR)
            _busy.value = true
            try { fetchAccounting(client, true) } finally { _busy.value = false }
          } catch (e: Exception) {
            addLog("Borrado interrumpido: ${e.message}")
          } finally { endOp() }
        }
    }

    @Volatile private var calibrating = false

    fun startCalibration() {
        if (!puede(Proc.CALIBRAR)) { addLog("Calibrar es del admin."); return }
        val client = mei ?: run { addLog("Conecta el equipo primero."); return }
        if (!beginOp()) { ocupado(); return }
        viewModelScope.launch {
          try {
            addLog("Iniciando modo calibración...")
            val (ok, raw) = withContext(Dispatchers.IO) { client.initiateCalibration() }
            addLog(if (ok) "Modo calibración iniciado." + client.calibrationNote
                   else "Calibración: sin confirmación. Crudo: $raw")
            if (ok) hecho(Proc.CALIBRAR)

            if (ok && client is AdvanceClient) {
                calibrating = true
                try {
                    val res = withContext(Dispatchers.IO) { client.awaitCalibration() }
                    addLog(when (res) {
                        -1 -> "Calibración: el equipo no terminó en 2 minutos. Reinícialo (sácalo y vuelve a instalarlo en el cashbox)."
                        -2 -> "Calibración: se perdió la comunicación con el equipo. Reinícialo para salir del modo calibración."
                        else -> "Calibración terminada (resultado $res). Reinicia el equipo (sácalo y vuelve a instalarlo en el cashbox) para salir del modo calibración."
                    })
                } finally {
                    calibrating = false
                    if (client.lastCalibrationTrace.isNotEmpty()) addLog("Calibración, tramas del sondeo: ${client.lastCalibrationTrace}")
                }
            }
          } catch (e: Exception) {
            calibrating = false
            addLog("Calibración interrumpida: ${e.message}")
          } finally { endOp() }
        }
    }

    fun resetFlash() { if (!cambiandoCuenta && !flashing && !_flash.value.running) _flash.value = FlashUi() }


    fun iniciarProcedimiento(r: Receta) {
        recetaActual = r
        if (!exigir(Proc.BILLSET) || !exigir(Proc.INTERFAZ) || _igt.value.activo) return
        if (_demo.value || flashing || opRunning || calibrating || _busy.value || _flash.value.running) { ocupado(); return }
        if (!nube.esAdmin && _status.value.model.trim() !in r.modelosProbados) {
            igtFin(false, "El modelo ${_status.value.model} aún no se ha probado con «${r.nombre}»: solo el admin puede hacerlo primero."); return
        }
        val adv = mei as? AdvanceClient
        if (adv == null || !_connected.value) { igtFin(false, "Conecta un SC Advance primero."); return }
        viewModelScope.launch {
            _igt.value = IgtUi(activo = true, mensaje = "Leyendo el estado del billetero…")
            val boot = withContext(Dispatchers.IO) { adv.readBoot() }
            val st = _status.value
            val necesitaSw = !(boot.contains(r.boot) && st.firmwareApp.contains(r.app))
            val necesitaBs = necesitaSw || !(st.billSet.contains(r.billset) && st.billSet.contains(r.billsetVersion))
            addLog("${r.nombre}: estado actual — Boot $boot, aplicación ${st.firmwareApp}, bill-set ${st.billSet}, interfaz ${Interfaz.nombre(_ifaz.value.valor)}")
            val sw = _library.value.firstOrNull { it.kind == FirmwareFile.KIND_SOFTWARE && it.software?.app == r.app }
            val bs = _library.value.firstOrNull { it.kind == FirmwareFile.KIND_ADVANCE && it.label == r.billset && it.version == r.billsetVersion }
            if (necesitaSw && sw == null) { igtFin(false, "Falta el Software de aplicación ${r.app} en la biblioteca: agrégalo en Preferencias → Archivos de firmware."); return@launch }
            if (necesitaBs && bs == null) { igtFin(false, "Falta el bill-set ${r.billset.takeLast(3)} versión ${r.billsetVersion} en la biblioteca: agrégalo en Preferencias → Archivos de firmware."); return@launch }
            igtCola.clear()
            if (necesitaSw && sw != null) igtCola.addLast(sw)
            if (necesitaBs && bs != null) igtCola.addLast(bs)
            addLog("${r.nombre}: procedimiento iniciado (" + (if (necesitaSw) "Software, " else "") + (if (necesitaBs) "bill-set ${r.billset.takeLast(3)}, " else "") + "interfaz ${Interfaz.nombre(r.interfaz)}).")
            igtSiguiente()
        }
    }

    private fun igtSiguiente() {
        val f = igtCola.removeFirstOrNull()
        if (f == null) { igtFinal(); return }
        val que = if (f.kind == FirmwareFile.KIND_SOFTWARE) "el Software" else "el bill-set ${f.label}"
        _igt.value = _igt.value.copy(mensaje = "Escribiendo $que… no desconectes el cable.")
        _flash.value = FlashUi(file = f)
        startFlash()
        viewModelScope.launch {
            delay(1500)
            if (_igt.value.activo && !_flash.value.running && !_flash.value.done) igtFin(false, _flash.value.error.ifEmpty { "No se pudo iniciar la escritura." })
        }
    }

    private fun igtTrasEscritura(coincide: Boolean) {
        viewModelScope.launch {
            delay(400)
            if (!_igt.value.activo) return@launch
            if (!coincide) { igtFin(false, "Después de escribir, las versiones leídas no son las esperadas: se detiene el procedimiento. Revisa el Registro."); return@launch }
            igtSiguiente()
        }
    }

    private fun igtFinal() {
        viewModelScope.launch {
            _igt.value = _igt.value.copy(mensaje = "Comprobando la interfaz…")
            val limite = System.currentTimeMillis() + 30000
            while (System.currentTimeMillis() < limite && (_busy.value || opRunning || !_connected.value || _ifaz.value.valor == null)) delay(300)
            var v = _ifaz.value.valor
            if (v == null) { igtFin(false, "No pude leer la interfaz del billetero."); return@launch }
            if (v != recetaActual.interfaz) {
                cambiarInterfaz(recetaActual.interfaz)
                delay(800)
                val limite2 = System.currentTimeMillis() + 60000
                while (System.currentTimeMillis() < limite2 && (opRunning || _ifaz.value.trabajando)) delay(400)
                v = _ifaz.value.valor
            }
            val boot = withContext(Dispatchers.IO) { (mei as? AdvanceClient)?.readBoot() }.orEmpty().ifEmpty { "—" }
            val st = _status.value
            val r = recetaActual
            val ok = v == r.interfaz && boot.contains(r.boot) && st.firmwareApp.contains(r.app) &&
                st.billSet.contains(r.billset) && st.billSet.contains(r.billsetVersion)
            val resumen = "Boot $boot · aplicación ${st.firmwareApp} · bill-set ${st.billSet} · interfaz ${Interfaz.nombre(v)}"
            igtFin(ok, if (ok) "Listo. $resumen" else "Terminó, pero el estado final no es el esperado: $resumen")
        }
    }

    private fun igtFin(ok: Boolean, mensaje: String) {
        igtCola.clear()
        _igt.value = IgtUi(activo = false, listo = true, ok = ok, mensaje = mensaje)
        addLog("${recetaActual.nombre}: " + (if (ok) "terminado bien. " else "DETENIDO. ") + mensaje)
    }

    fun cerrarIgt() { if (!_igt.value.activo) _igt.value = IgtUi() }


    fun cerrarDiag() { if (!_diag.value.leyendo) _diag.value = DiagUi() }

    data class DiagProg(val activo: Boolean = false, val auto: Boolean = false, val pct: Float = 0f, val texto: String = "", val aviso: String = "", val info: Boolean = false)
    private val _diagProg = MutableStateFlow(DiagProg())
    val diagProg: StateFlow<DiagProg> = _diagProg
    @Volatile private var diagCancelar = false
    fun cancelarDiagnostico() { if (_diagProg.value.activo) { diagCancelar = true; _diagProg.update { it.copy(texto = "Cancelando…") } } }
    fun diagAvisoVisto() { if (!_diagProg.value.activo) _diagProg.value = DiagProg() }

    private val diagPrefs by lazy { getApplication<Application>().getSharedPreferences("billmon_diag", android.content.Context.MODE_PRIVATE) }
    private fun hoyDiag() = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())

    private fun explicar(e: Exception): String = when (e) {
        is java.io.IOException -> "Se perdió la comunicación (cable o red). Revisa la conexión y vuelve a intentar."
        is java.util.concurrent.TimeoutException -> "El equipo tardó demasiado en responder. Vuelve a intentar."
        is SecurityException -> "Falta un permiso del teléfono."
        else -> "Ocurrió un error inesperado. El detalle quedó en el Registro."
    }

    private fun errDiag(err: String) = if (err.startsWith("sin respuesta")) "el billetero no respondió" else err

    private fun avisoDiag(err: String) =
        (if (err == "cancelado") "Diagnóstico cancelado." else "El diagnóstico no terminó (${errDiag(err)}).") +
            " Para que el billetero salga del modo diagnóstico: sácalo del cashbox, espera 5 segundos y vuélvelo a poner."

    private fun diagnosticoAutomatico() {
        if (mei !is AdvanceClient || !_connected.value || _demo.value || flashing || !puede(Proc.LEER)) return
        val serie = _status.value.serial
        if (serie.isBlank() || DemoClient.isDemoSerial(serie)) return
        if (diagPrefs.getString("dia:$serie", "") == hoyDiag() || _diagProg.value.activo) return
        if (!beginOp()) return
        diagCancelar = false
        _diagProg.value = DiagProg(activo = true, auto = true, pct = 0f, texto = "Empieza en 5 s. Quita los billetes de la boca del billetero.")
        viewModelScope.launch {
            fun sigueIgual() = _connected.value && _status.value.serial == serie
            for (s in 5 downTo 1) {
                if (diagCancelar || !sigueIgual()) break
                _diagProg.update { it.copy(texto = "Empieza en $s s. Quita los billetes de la boca del billetero.") }
                delay(1000)
            }
            if (diagCancelar || !sigueIgual()) {
                if (diagCancelar) diagPrefs.edit().putString("dia:$serie", hoyDiag()).apply()
                val cancelo = diagCancelar
                diagCancelar = false
                _diagProg.value = if (cancelo) DiagProg(aviso = "Diagnóstico automático cancelado. No se repetirá hoy en este billetero.", info = true) else DiagProg()
                endOp()
                addLog("Diagnóstico automático cancelado" + if (sigueIgual()) " (no se vuelve a ofrecer hoy a esta serie)." else ".")
                return@launch
            }
            _diagProg.value = DiagProg()
            leerDiagnostico(auto = true, reservada = true)
        }
    }

    private fun guardarDiagnosticoNube(r: DiagResultado, st: DeviceStatus, d: Diag, auto: Boolean) {
        val ts = System.currentTimeMillis()
        val nul = org.json.JSONObject.NULL
        val v = org.json.JSONObject().put("serie", r.serie).put("mda", r.mda).put("maq", nube.maquinas.resumen(r.mda) ?: "").put("modelo", r.modelo)
            .put("app", st.firmwareApp).put("bs", st.billSet).put("sensor", r.sensor).put("umbral", r.umbral)
            .put("a", r.a).put("c", r.c).put("e", r.e).put("f", r.f).put("ok", r.valido)
            .put("vida", r.realVida ?: nul).put("rec", r.reciente?.pct ?: nul).put("sis", r.sistema ?: nul)
            .put("hex", d.hex).put("fin", d.finalHex).put("ver", APP_VERSION).put("auto", auto).put("t", ts)
            .put("usuario", nube.nombre ?: nube.email)
        val clave = "dg:${r.serie}:" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date(ts))
        val arr = org.json.JSONArray(diagPrefs.getString("pend", "[]"))
        arr.put(org.json.JSONObject().put("k", clave).put("v", v).put("ts", ts))
        while (arr.length() > 200) arr.remove(0)
        diagPrefs.edit().putString("pend", arr.toString()).apply()
    }

    private fun subirDiagnosticosPend() {
        val arr = org.json.JSONArray(diagPrefs.getString("pend", "[]"))
        if (arr.length() == 0) return
        var n = 0
        while (arr.length() > 0) {
            val o = arr.getJSONObject(0)
            val err = nube.subirTrama(o.getString("k"), o.getJSONObject("v"), o.getLong("ts"))
            if (err != null) { addLog("Diagnósticos: no se pudo subir a la nube ($err)"); break }
            arr.remove(0); n++
        }
        diagPrefs.edit().putString("pend", arr.toString()).apply()
        if (n > 0) addLog("Diagnósticos: $n subido(s) a la nube.")
    }

    fun exportarDiagnosticosNube(uri: android.net.Uri) {
        if (!exigirAdmin()) return
        viewModelScope.launch {
            val err = withContext(Dispatchers.IO) {
                try {
                    val out = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                    if (out == null) "No se pudo abrir el archivo de destino." else out.use { nube.bajarDiagnosticosCsv(it) }
                } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            }
            addLog("Diagnósticos de la nube: " + (err ?: "guardados en un CSV."))
        }
    }

    val traza: TrazaUsb by lazy { TrazaUsb(java.io.File(getApplication<Application>().applicationContext.filesDir, "tramas")).also { usb.traza = it } }
    private val _trazaActiva = MutableStateFlow(true)
    val trazaActiva: StateFlow<Boolean> = _trazaActiva
    fun trazaResumen(): String = traza.resumen()

    fun activarTraza(si: Boolean) {
        if (!exigirAdmin()) return
        traza.activa = si; _trazaActiva.value = si
        addLog(if (si) "Tramas USB: se guardan de nuevo." else "Tramas USB: en pausa.")
    }

    fun limpiarTraza() { if (!exigirAdmin()) return; traza.limpiar(); addLog("Tramas USB borradas.") }

    fun maquinaDe(mda: String?): String? = nube.maquinas.resumen(mda)

    private val _archivosMsg = MutableStateFlow("")
    val archivosMsg: StateFlow<String> = _archivosMsg

    fun agregarFirmwares(uris: List<android.net.Uri>) {
        if (flashing) return
        if (!puede(Proc.BILLSET)) { _archivosMsg.value = "Solo el admin puede agregar archivos."; return }
        if (uris.isEmpty()) return
        _archivosMsg.value = "Leyendo ${uris.size} archivo(s)…"
        viewModelScope.launch {
            var ok = 0
            val fallos = ArrayList<String>()
            for (uri in uris) {
                val r = withContext(Dispatchers.IO) {
                    try {
                        val cr = getApplication<Application>().contentResolver
                        val nombre = (cr.query(uri, null, null, null, null)?.use { c ->
                            val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (c.moveToFirst() && i >= 0) c.getString(i) else null
                        } ?: "archivo.bin").replace(Regex("[^A-Za-z0-9._-]"), "_")
                        val datos = cr.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                        val (file, err) = FirmwareFile.parse(nombre, datos)
                        if (file == null) Triple<Boolean, String, String>(false, err, nombre)
                        else {
                            if (nube.esAdmin) nube.bs.agregar(file.name, file.data) else java.io.File(libDir, file.name).writeBytes(file.data)
                            Triple<Boolean, String, String>(true, "", nombre)
                        }
                    } catch (e: Exception) { Triple<Boolean, String, String>(false, e.message ?: e.javaClass.simpleName, "archivo") }
                }
                if (r.first) ok++ else fallos.add("${r.third}: ${r.second}")
            }
            if (ok > 0) { refreshLibrary(); sincronizarPronto() }
            _archivosMsg.value = "Agregados: $ok de ${uris.size}." + if (fallos.isNotEmpty()) " No se pudieron agregar → " + fallos.joinToString(" · ") else ""
            addLog("Archivos de firmware: " + _archivosMsg.value)
        }
    }

    fun exportarResumenCsv(uri: android.net.Uri) {
        if (!exigirAdmin()) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val texto = armarResumenCsv()
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use { it.write(texto.toByteArray(Charsets.UTF_8)) }
                        ?: throw IllegalStateException("no se pudo abrir el archivo de destino")
                }
                addLog("Resumen de billeteros guardado.")
            } catch (e: Exception) { addLog("No se pudo guardar el resumen: ${e.message}") }
        }
    }

    private fun armarResumenCsv(): String {
        fun c(s: String?) = "\"" + (s ?: "").replace("\"", "\"\"") + "\""
        val sb = StringBuilder("\uFEFF")
        sb.append("serie;MDA;maquina_modelo;maquina_juego;maquina_fabricante;maquina_posicion;billetero_modelo;aplicacion;bill_set;interfaz;aceptados;rechazados;aceptacion_pct;ultima_lectura\n")
        val series = (mdaStore.mdaSeries().map { it.removePrefix("mda:").removePrefix("mdats:") } + mdaStore.infoSeries())
            .toSortedSet().filter { it.isNotBlank() && it != "—" && !DemoClient.isDemoSerial(it) }
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        for (serie in series) {
            val mda = mdaStore.mda(serie); val i = mdaStore.info(serie); val m = nube.maquinas.de(mda)
            val l = store.history(serie).firstOrNull(); val ifz = mdaStore.ifaz(serie)?.ultima
            sb.append(listOf(
                c(serie), c(mda), c(m?.modelo), c(m?.juego), c(m?.fabricante), c(m?.posicion), c(i?.modelo), c(i?.firmware), c(i?.billSet),
                c(if (ifz == null) "" else Interfaz.nombre(ifz)), l?.accepted?.toString() ?: "", l?.rejected?.toString() ?: "",
                l?.let { "%.1f".format(java.util.Locale.US, it.rate) } ?: "", l?.let { fmt.format(java.util.Date(it.timestamp)) } ?: ""
            ).joinToString(";")).append("\n")
        }
        return sb.toString()
    }

    private val _trazaNube = MutableStateFlow("")
    val trazaNube: StateFlow<String> = _trazaNube

    @Volatile private var subiendoTramas = false

    private fun subirTramas() {
        if (!nube.disponible || nube.email.isEmpty() || subiendoTramas) return
        if (System.currentTimeMillis() - nube.ultimaSubidaTramas() < 3 * 3_600_000L) return
        nube.marcarSubidaTramas()
        subiendoTramas = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                var n = 0
                try { subirDiagnosticosPend() } catch (e: Exception) { addLog("Diagnósticos: error al subir (${e.message})") }
                for (f in traza.pendientes()) {
                    val s = traza.leer(f) ?: continue
                    val clave = "tr:${traza.instalacion()}:${f.name.removeSuffix(".txt")}"
                    val v = org.json.JSONObject().put("serie", s.serie).put("modelo", s.modelo).put("archivo", s.archivo).put("tam", s.tam)
                        .put("tramas", s.tramas).put("mda", mdaStore.mda(s.serie) ?: "").put("maq", nube.maquinas.resumen(mdaStore.mda(s.serie)) ?: "").put("ver", APP_VERSION).put("usuario", nube.nombre ?: nube.email).put("gz", s.gzBase64)
                    val err = nube.subirTrama(clave, v, System.currentTimeMillis())
                    if (err != null) { addLog("Tramas USB: no se pudo subir a la nube ($err)"); break }
                    traza.marcarSubida(f); n++
                }
                if (n > 0) addLog("Tramas USB: $n sesión(es) subida(s) a la nube.")
            } catch (e: Exception) {
                addLog("Tramas USB: error al subir (${e.message})")
            } finally { subiendoTramas = false }
        }
    }

    @Volatile private var tramasSoloNuevas = true
    fun elegirTramasNube(soloNuevas: Boolean) { tramasSoloNuevas = soloNuevas }

    fun exportarTrazasNube(uri: android.net.Uri) {
        if (!exigirAdmin()) return
        _trazaNube.value = "Bajando de la nube…"
        viewModelScope.launch {
            val err = withContext(Dispatchers.IO) {
                try {
                    val out = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                    if (out == null) "No se pudo abrir el archivo de destino."
                    else out.use { nube.bajarTramasZip(it, tramasSoloNuevas) { i, total -> _trazaNube.value = "Bajando de la nube… $i de $total" } }
                } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            }
            _trazaNube.value = err ?: "Listo: tramas de la nube guardadas en el ZIP."
            addLog("Tramas USB de la nube: " + (err ?: "guardadas en un ZIP."))
        }
    }

    fun exportarTraza(uri: android.net.Uri) {
        if (!exigirAdmin()) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use { traza.exportarZip(it, nube.nombre ?: nube.email) }
                        ?: throw IllegalStateException("no se pudo abrir el archivo de destino")
                }
                addLog("Tramas USB guardadas (${traza.resumen()}).")
            } catch (e: Exception) { addLog("No se pudieron guardar las tramas: ${e.message}") }
        }
    }

    private val _falla = MutableStateFlow("")
    val falla: StateFlow<String> = _falla

    private suspend fun leerEstado(client: ValidatorClient) {
        val adv = client as? AdvanceClient ?: return
        val est = withContext(Dispatchers.IO) { adv.readEstado() } ?: return
        val txt = "%04X/%04X".format(est.first, est.second)
        val mal = adv.enFalla(est.first)
        addLog("Estado del billetero: $txt" + if (mal) " (señal de falla)" else "")
        _falla.value = if (mal) "El billetero reporta falla al encender (estado $txt). No lo pongas en la máquina: revisa sensores, conectores y placa." else ""
    }

    fun leerDiagnostico(auto: Boolean = false, reservada: Boolean = false) {
        if (!auto && !exigirAdmin()) return
        val adv = mei as? AdvanceClient
        if (adv == null || !_connected.value || _demo.value) { if (reservada) endOp(); if (!auto) _diag.value = DiagUi(mensaje = "Conecta un SC Advance primero."); return }
        if (!reservada && !beginOp()) { if (!auto) ocupado(); return }
        val st = _status.value
        if (!auto) diagCancelar = false
        _diagProg.value = DiagProg(activo = true, auto = auto, pct = 0f, texto = "Diagnóstico en curso…")
        _busy.value = true
        _diag.value = DiagUi(leyendo = true, mensaje = "Leyendo…")
        viewModelScope.launch {
            try {
                val (d, err) = withContext(Dispatchers.IO) { adv.readDiagnostic({ p -> _diagProg.update { it.copy(pct = p) } }, { diagCancelar }) }
                if (d == null) { addLog("Diagnóstico: $err"); _diag.value = DiagUi(mensaje = "No se pudo leer: ${errDiag(err)}"); _diagProg.value = DiagProg(auto = auto, aviso = avisoDiag(err)); return@launch }
                val mda = mdaStore.mda(st.serial).orEmpty()
                val acc = _accounting.value
                val vida = acc?.takeIf { it.inserted > 0 }?.let { it.accepted * 100.0 / it.inserted }
                val rec = Rendimiento.reciente(store.history(st.serial))
                val sis = _weekly.value?.pct(mda)?.let { it * 100 }
                val cnt = _weekly.value?.conteo(mda)
                val r = DiagResultado(st.serial, mda, st.model, d.sensor, d.umbral, d.a, d.c, d.e, d.f, vida, rec, sis, cnt, d.valido)
                fun p(x: Double?) = if (x == null) "—" else "%.1f%%".format(java.util.Locale.US, x)
                addLog("Diagnóstico: serie ${st.serial} · MDA ${mda.ifEmpty { "—" }} · ${st.model} · aplicación ${st.firmwareApp} · bill-set ${st.billSet} · sensor ${d.sensor}/${d.umbral} · A=${d.a} C=${d.c} E=${d.e} F=${d.f}" +
                    " · real de vida ${p(vida)} · real reciente ${p(rec?.pct)}" + (rec?.let { " (${"%.1f".format(java.util.Locale.US, it.dias)} días, ${it.insertados} billetes)" } ?: "") + " · sistema ${p(sis)}" +
                    (cnt?.let { " (${it.first} acept., ${it.second} rech.)" } ?: ""))
                addLog("Diagnóstico bruto: ${d.hex} final ${d.finalHex}" + if (d.valido) "" else " (formato inesperado)")
                _diag.value = DiagUi(resultado = r, mensaje = "Listo. Quedó en el Registro.")
                diagPrefs.edit().putString("dia:${st.serial}", hoyDiag()).apply()
                _diagProg.value = DiagProg()
                guardarDiagnosticoNube(r, st, d, auto)
                sincronizarPronto()
            } catch (e: Exception) {
                addLog("Diagnóstico interrumpido: ${e.message}"); _diag.value = DiagUi(mensaje = "Interrumpido: ${explicar(e)}"); _diagProg.value = DiagProg(auto = auto, aviso = avisoDiag(explicar(e)))
            } finally { _busy.value = false; endOp() }
        }
    }

    fun pickFirmware(uri: android.net.Uri) {
        if (flashing) return
        if (!puede(Proc.BILLSET)) { addLog("Solo el admin puede agregar archivos de bill-set."); return }
        viewModelScope.launch {
            val (file, err) = withContext(Dispatchers.IO) {
                try {
                    val cr = getApplication<Application>().contentResolver
                    val name = cr.query(uri, null, null, null, null)?.use { c ->
                        val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (c.moveToFirst() && i >= 0) c.getString(i) else null
                    } ?: "archivo.bin"
                    val data = cr.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                    FirmwareFile.parse(name.replace(Regex("[^A-Za-z0-9._-]"), "_"), data)
                } catch (e: Exception) { null to "No se pudo leer el archivo: ${e.message}" }
            }
            _flash.value = FlashUi(file = file, error = err)
            if (file != null) {
                withContext(Dispatchers.IO) {
                    try {
                        if (nube.esAdmin) { nube.bs.agregar(file.name, file.data); sincronizarPronto() }
                        else java.io.File(libDir, file.name).writeBytes(file.data)
                    } catch (e: Exception) { addLog("No se pudo guardar ${file.name} en la biblioteca (${e.message ?: e.javaClass.simpleName}).") }
                }
                refreshLibrary()
                addLog("Bill-set elegido y guardado: ${file.name} (#${file.label}, ${file.data.size} B)")
            }
        }
    }

    private fun step(text: String, progress: Int = -1) =
        _flash.update { it.copy(step = text, progress = if (progress >= 0) progress else it.progress) }

    private suspend fun awaitPermission(): Boolean =
        suspendCancellableCoroutine { c -> usb.requestPermission { if (c.isActive) c.resume(it) } }

    private suspend fun awaitReenum(old: String?, timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        val end = System.currentTimeMillis() + timeoutMs
        var gone = false
        while (System.currentTimeMillis() < end) {
            val d = usb.findDevice()?.deviceName
            if (d == null) gone = true else if (d != old || gone) return@withContext true
            delay(150)
        }
        false
    }

    private fun deviceKind(): String = when (usb.productId()) {
        UsbSerialManager.SC83_PID -> FirmwareFile.KIND_SC83
        UsbSerialManager.ADVANCE_PID -> FirmwareFile.KIND_ADVANCE
        else -> "?"
    }

    private fun kindName(k: String) = when (k) {
        FirmwareFile.KIND_ADVANCE -> "SC Advance"
        FirmwareFile.KIND_SC83 -> "Cashflow SC83"
        else -> "desconocido"
    }

    private suspend fun runFlashAdvance(f: FirmwareFile, normal: Boolean): String? {
        val io = Dispatchers.IO
        if (normal) {
            step("Pasando a modo descarga", 0)
            val old = usb.openName()
            val adv = mei as? AdvanceClient ?: return "El equipo no está conectado como SC Advance."
            val e0 = withContext(io) { adv.beginDownload() }
            if (e0 != null) return e0
            usb.close(); mei = null
            _connected.value = false
            if (!awaitReenum(old, 20000)) return "El equipo no volvió en modo descarga (respuesta a 0A: ${adv.lastBeginResp.ifEmpty { "ninguna" }}). Tenía la aplicación ${_status.value.firmwareApp}."
            delay(800)
        } else {
            usb.close(); mei = null
            _connected.value = false
        }
        step("Abriendo conexión", 0)
        if (!awaitPermission()) return "Permiso USB denegado."
        withContext(io) { usb.open(); usb.resetEndpoints(3) }

        if (usb.productId() != UsbSerialManager.ADVANCE_PID) {
            usb.close()
            return "El equipo abierto no es un SC Advance (PID ${"%04X".format(usb.productId())}). Deja un solo validador conectado."
        }

        val adv = AdvanceClient(usb)
        adv.newSession()
        step("Iniciando escritura", 0)
        var e1: String? = null
        for (intento in 0 until 6) {
            e1 = withContext(io) { adv.confirmDownload() }
            if (e1 == null || !e1.contains("no respondió")) break
            step("Esperando al equipo (${intento + 1}/6)", 0)
            delay(1200)
            if (!awaitPermission()) return "Permiso USB denegado."
            withContext(io) { try { usb.close(); usb.open(); usb.resetEndpoints(1); adv.newSession() } catch (e: Exception) { addLog("USB: no se pudo reabrir la conexión (${e.message ?: e.javaClass.simpleName}).") } }
        }
        if (e1 != null) return e1

        val total = f.records.size
        for ((i, rec) in f.records.withIndex()) {
            step("Escribiendo registro ${i + 1} de $total", (i + 1) * 95 / total)
            val e = withContext(io) { adv.writeRecord(rec, i + 1) }
            if (e != null) return e
        }
        addLog("Escritura: $total registros enviados.")
        step("Cerrando escritura", 96)
        val e2 = withContext(io) { adv.finishDownload() }
        if (e2 != null) return e2

        step("Reiniciando equipo", 98)
        val old = usb.openName()
        usb.close()
        if (!awaitReenum(old, 45000)) return "El equipo no volvió después de reiniciar."
        return null
    }

    private suspend fun runFlash(f: FirmwareFile, normal: Boolean): String? {
        if (f.kind == FirmwareFile.KIND_ADVANCE || f.kind == FirmwareFile.KIND_SOFTWARE) return runFlashAdvance(f, normal)
        val io = Dispatchers.IO
        if (normal) {
            step("Pasando a modo descarga", 0)
            val old = usb.openName()
            withContext(io) {
                usb.resetEndpoints(1)
                usb.transact(FirmwareFlasher.enterDownload, UsbSerialManager.ANY_STX, 1500, 1500)
            }
            usb.close(); mei = null
            _connected.value = false
            if (!awaitReenum(old, 20000)) return "El equipo no volvió en modo descarga."
            delay(1500)
        } else {
            usb.close(); mei = null
            _connected.value = false
        }
        step("Abriendo conexión", 0)
        if (!awaitPermission()) return "Permiso USB denegado."

        withContext(io) { usb.open(); usb.resetEndpoints(3) }

        step("Iniciando escritura", 0)

        var e1: String? = null
        for (intento in 0 until 6) {
            e1 = withContext(io) { FirmwareFlasher.sendAcked(usb, FirmwareFlasher.enterDownload, "Modo descarga") }
            if (e1 == null || !e1.contains("no respondió")) break
            step("Esperando al equipo (${intento + 1}/6)", 0)
            delay(1200)
            if (!awaitPermission()) return "Permiso USB denegado."
            withContext(io) { try { usb.close(); usb.open(); usb.resetEndpoints(1) } catch (e: Exception) { addLog("USB: no se pudo reabrir la conexión (${e.message ?: e.javaClass.simpleName}).") } }
        }
        if (e1 != null) return e1
        e1 = withContext(io) { FirmwareFlasher.sendAcked(usb, FirmwareFlasher.start, "Inicio") }
        if (e1 != null) return e1

        val B = FirmwareFile.BLOCK
        for (i in 0 until FirmwareFile.BLOCKS) {
            step("Escribiendo bloque ${i + 1} de ${FirmwareFile.BLOCKS}", (i + 1) * 95 / FirmwareFile.BLOCKS)
            val payload = f.data.copyOfRange(i * B, minOf(f.data.size, (i + 1) * B))
            val e = withContext(io) {
                FirmwareFlasher.sendAcked(usb, FirmwareFlasher.blockFrame(i, payload), "Bloque ${i + 1}")
            }
            if (e != null) return e
        }
        addLog("Escritura: 64 bloques enviados.")
        step("Cerrando escritura", 96)
        val e2 = withContext(io) {
            FirmwareFlasher.sendAcked(usb, FirmwareFlasher.finish, "Cierre")
                ?: FirmwareFlasher.sendAcked(usb, FirmwareFlasher.reboot, "Reinicio")
        }
        if (e2 != null) return e2

        step("Reiniciando equipo", 98)
        val old = usb.openName()
        usb.close()
        if (!awaitReenum(old, 45000)) return "El equipo no volvió después de reiniciar."
        return null
    }

    private fun runFlashDemo(f: FirmwareFile) {
        flashing = true
        _busy.value = true
        _flash.value = _flash.value.copy(running = true, done = false, ok = false, message = "", progress = 0, step = "Preparando (demo)")
        addLog("Demo: escritura simulada de bill-set #${f.label}.")
        viewModelScope.launch {
            for (p in 5..95 step 5) { step("Escribiendo (demo)", p); delay(120) }
            _status.value = _status.value.copy(billSet = f.label)
            flashing = false
            _busy.value = false
            _flash.update { it.copy(running = false, done = true, progress = 100, ok = true, message = "Listo (demo). Bill-set simulado: ${f.label}") }
            addLog("Demo: bill-set simulado ahora ${f.label}.")
        }
    }

    fun startFlash() {
        if (!sesionOperativa()) return
        val f = _flash.value.file ?: return
        if (flashing || _flash.value.running) return
        if (calibrating || opRunning) { ocupado(); return }
        if (_busy.value) { addLog("Espera a que termine la lectura en curso antes de escribir."); return }
        if (_demo.value) { runFlashDemo(f); return }
        if (f.kind == FirmwareFile.KIND_SOFTWARE && !nube.esAdmin && (!puede(Proc.BILLSET) || !_igt.value.activo)) { val m = "El Software solo se escribe con «Actualizar para IGT Trimline» y el permiso «Cargar bill-set y Software»."; addLog(m); _flash.update { it.copy(error = m) }; return }

        if (!puede(Proc.BILLSET) && !billsetProbado(f.name)) {
            val m = "Este bill-set aún no lo ha probado el admin en un ${_status.value.model.takeIf { it != "—" } ?: "billetero de este modelo"}; solo el admin puede escribirlo primero."
            addLog(m); _flash.update { it.copy(error = m) }; return
        }

        if (!usb.deviceFound()) { addLog("Escritura: conecta el equipo primero."); return }
        val kind = deviceKind()

        val msg = when {
            (f.kind == FirmwareFile.KIND_ADVANCE || f.kind == FirmwareFile.KIND_SOFTWARE) && kind != FirmwareFile.KIND_ADVANCE ->
                "El archivo es de un SC Advance y el equipo conectado no es un Advance (${kindName(kind)}, PID ${"%04X".format(usb.productId())}); no se escribe nada."
            f.kind == FirmwareFile.KIND_SC83 && kind == FirmwareFile.KIND_ADVANCE ->
                "El archivo es de un Cashflow SC83 y el equipo conectado es un SC Advance; no se escribe nada."
            else -> null
        }
        if (msg != null) {
            addLog(msg)
            _flash.update { it.copy(error = msg) }
            return
        }
        val normal = _status.value.connected && mei != null
        flashing = true
        _busy.value = true
        _flash.value = _flash.value.copy(running = true, done = false, ok = false, message = "", progress = 0, step = "Preparando")
        addLog("Escritura de bill-set #${f.label} iniciada (${if (normal) "modo normal" else "modo descarga"}).")
        viewModelScope.launch {
            val err = try { runFlash(f, normal) } catch (e: Exception) { "Error: ${e.message}" }
            if (err != null) {
                addLog("Escritura falló: $err")
                if (_igt.value.activo) igtFin(false, "Falló la escritura: $err")
                flashing = false
                _busy.value = false
                usb.close(); mei = null
                _connected.value = false
                _status.value = DeviceStatus(state = "Desconectado")
                _flash.update {
                    it.copy(running = false, done = true, ok = false,
                        message = "$err\nEl equipo puede haber quedado en modo descarga: vuelve a elegir el archivo y escribir, o desenchúfalo y reconecta.")
                }
                return@launch
            }
            addLog("Escritura terminada. Reconectando para verificar...")
            step("Verificando", 99)
            flashing = false
            _busy.value = false
            _status.value = DeviceStatus(state = "Desconectado")
            _accounting.value = null
            _history.value = emptyList()
            connect()

            val end = System.currentTimeMillis() + 45000
            while (System.currentTimeMillis() < end &&
                (_status.value.billSet == "—" || _busy.value || !_connected.value)) delay(300)
            val ahora = _status.value.billSet
            var coincide = ahora.contains(f.label)
            if (f.kind == FirmwareFile.KIND_SOFTWARE) {
                val boot = withContext(Dispatchers.IO) { (mei as? AdvanceClient)?.readBoot() }.orEmpty()
                val inf = f.software
                coincide = coincide && inf != null && boot.contains(inf.boot) && _status.value.firmwareApp.contains(inf.app)
                addLog("Boot tras escribir: $boot · aplicación: ${_status.value.firmwareApp} (esperado Boot ${inf?.boot}, aplicación ${inf?.app})")
            }
            addLog("Bill-set tras escribir: $ahora (esperado #${f.label})")

            if (coincide && nube.esAdmin && f.kind != FirmwareFile.KIND_SOFTWARE) {
                val modelo = _status.value.model
                if (nube.bs.marcarProbado(f.name, modelo, nube.nombre ?: nube.email)) { addLog("Bill-set ${f.name} probado en $modelo: los técnicos ya pueden escribirlo."); sincronizarPronto() }
                hecho(Proc.BILLSET)
            }
            if (_igt.value.activo) igtTrasEscritura(coincide)
            _flash.update {
                it.copy(running = false, done = true, progress = 100, ok = true,
                    message = if (ahora == "—") "Escritura terminada, pero no pude leer el bill-set. Reconecta el equipo."
                    else if (coincide) "Listo. Bill-set leído: $ahora"
                    else "Escritura terminada. Bill-set leído: $ahora (archivo #${f.label}). Compáralo con STS.")
            }
        }
    }

    private fun vaciarRegistro() {
        try { logWriter.submit {}.get(3, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) { aviso("vaciar registro", e) }
    }

    private val etiquetas = Etiquetas(app.applicationContext, viewModelScope, { addLog(it) }, { publicarConfig() }) { labelData() }
    val print: StateFlow<PrintUi> get() = etiquetas.print
    val labelPrefs: StateFlow<LabelPrefs> get() = etiquetas.labelPrefs
    fun setLabelPrefs(p: LabelPrefs) { if (exigirAdmin()) etiquetas.setLabelPrefs(p) }
    fun labelStyle(p: LabelPrefs) = etiquetas.estilo(p)
    fun labelScan() { if (exigirAdmin()) etiquetas.labelScan() }
    fun labelNote(m: String) = etiquetas.labelNote(m)
    fun labelStopScan() = etiquetas.labelStopScan()
    fun labelConnect(f: P12Printer.Found) { if (exigirAdmin()) etiquetas.labelConnect(f) }
    fun labelConnectLast() { if (exigir(Proc.IMPRIMIR)) etiquetas.labelConnectLast() }
    fun labelForget() { if (exigirAdmin()) etiquetas.labelForget() }
    fun labelPrint() {
        if (!exigir(Proc.IMPRIMIR)) return
        if (!impresoraCompartidaLista()) return
        etiquetas.labelPrint()
    }
    private fun impresoraCompartidaLista(): Boolean {
        val etq = cfgStore.valor()?.optJSONObject("etq")
        val hayImpresora = etq?.has("addr") == true || etq?.optJSONObject("imp") != null
        if (!nube.esAdmin && !hayImpresora) {
            etiquetas.labelNote("El administrador debe compartir la impresora. Sincroniza después."); return false
        }
        return true
    }
    fun labelDisconnect() = etiquetas.labelDisconnect()

    fun labelData(): LabelData? {

        val (a, previa) = LabelPick.reading(_accounting.value, _history.value) ?: return null
        val s = _status.value
        val mda = _mdaMap.value[s.serial]
        val semanal = _weekly.value?.pct(mda)?.times(100.0)
        return LabelData(a.timestamp, s.model, s.serial, s.firmwareApp, s.billSet, mda, a.rate, semanal, previa)
    }

    fun exportBackup(uri: android.net.Uri) {
        if (!exigirAdmin()) return
        viewModelScope.launch {
            try {
                val (texto, resumen) = withContext(Dispatchers.IO) {
                    vaciarRegistro()
                    val hist = store.serials().associateWith { store.history(it) }
                    val reg = try { if (logFile.exists()) logFile.readLines() else emptyList() } catch (_: Exception) { emptyList() }
                    Backup.build(hist, reg, APP_VERSION, System.currentTimeMillis(), mdaStore.all().filterKeys { !DemoClient.isDemoSerial(it) }) to
                        "${hist.size} equipos, ${hist.values.sumOf { it.size }} lecturas, ${minOf(reg.size, Backup.MAX_LINEAS)} líneas de registro"
                }
                withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                        ?.use { it.write(texto.toByteArray(Charsets.UTF_8)) }
                        ?: throw IllegalStateException("no se pudo abrir el archivo de destino")
                }
                addLog("Respaldo exportado: $resumen.")
            } catch (e: Exception) {
                addLog("Exportación fallida: ${e.message}")
            }
        }
    }

    fun importBackup(uri: android.net.Uri) {
        if (!exigirAdmin()) return
        viewModelScope.launch {
            try {
                val texto = withContext(Dispatchers.IO) {
                    val bytes = getApplication<Application>().contentResolver.openInputStream(uri)
                        ?.use { it.readBytes() } ?: throw IllegalStateException("no se pudo leer el archivo")
                    if (bytes.size > 20_000_000) throw IllegalStateException("el archivo es demasiado grande para ser un respaldo")
                    String(bytes, Charsets.UTF_8)
                }
                val c = try { Backup.parse(texto) }
                        catch (e: org.json.JSONException) { throw IllegalStateException("el archivo no es un JSON válido") }
                val (nuevas, lineas) = withContext(Dispatchers.IO) {
                    var nuevas = 0
                    for ((serie, lista) in c.historial) nuevas += store.mergeIn(serie, lista)
                    mdaStore.mergeIn(c.mda.filterKeys { !DemoClient.isDemoSerial(it) })
                    vaciarRegistro()
                    val actual = try { if (logFile.exists()) logFile.readLines() else emptyList() } catch (_: Exception) { emptyList() }
                    val ya = actual.toHashSet()
                    val lineasNuevas = c.registro.distinct().count { it !in ya }
                    if (lineasNuevas > 0) {
                        val fusion = Backup.mergeLog(actual, c.registro)
                        logWriter.submit { logFile.writeText(fusion.joinToString("\n") + "\n") }.get(10, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    nuevas to lineasNuevas
                }
                _history.value = withContext(Dispatchers.IO) { store.history(_status.value.serial) }
                _mdaMap.value = mdaStore.all()
                addLog("Respaldo importado: ${c.historial.size} equipos en el archivo, $nuevas lecturas nuevas, $lineas líneas de registro nuevas.")
                sincronizarPronto()
            } catch (e: Exception) {
                addLog("No se pudo importar el respaldo: ${e.message}")
            }
        }
    }

    private val sessionLines = ArrayList<String>()
    private var lastDetail = ""

    fun fullLog(): String = try {
        logWriter.submit<String> {
            if (!logFile.exists()) "" else logFile.readLines().joinToString("\n") { l ->
                val tab = l.indexOf('\t')
                if (tab < 0) l else l.substring(0, tab) + "  " + l.substring(tab + 1)
            }
        }.get()
    } catch (_: Exception) { sessionLog() }

    fun fullLogAsync(onReady: (String) -> Unit) {
        viewModelScope.launch { onReady(withContext(Dispatchers.IO) { fullLog() }) }
    }

    fun clearLog() {
        if (!exigirAdmin()) return
        synchronized(sessionLines) { sessionLines.clear() }
        try { logWriter.execute { try { logFile.writeText("") } catch (e: Exception) { aviso("borrar registro", e) } } } catch (e: Exception) { aviso("borrar registro", e) }
        _log.value = listOf("${android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis())}  Registro limpiado.")
    }

    fun sessionLog(): String = synchronized(sessionLines) { sessionLines.joinToString("\n") }

    private fun addLog(msg: String) {
        val now = System.currentTimeMillis()
        val ts = android.text.format.DateFormat.format("HH:mm:ss", now)
        synchronized(sessionLines) { sessionLines.add("$ts  $msg") }
        _log.value = (listOf("$ts  $msg") + _log.value).take(MAX_UI_LINES)
        appendToFile(now, msg)
        traza.marca(msg)
    }

    private fun appendToFile(now: Long, msg: String) {
        val stamp = android.text.format.DateFormat.format("yyyy-MM-dd HH:mm:ss", now)
        val line = "$stamp\t${msg.replace('\n', ' ')}\n"
        try {
            logWriter.execute { try { logFile.appendText(line) } catch (e: Exception) { aviso("escribir registro", e) } }
        } catch (_: Exception) {  }
    }

    private fun loadSavedLog(): List<String> = try {
        if (!logFile.exists()) emptyList() else {
            val lines = logFile.readLines()
            if (lines.size > MAX_FILE_LINES)
                logFile.writeText(lines.takeLast(MAX_FILE_LINES).joinToString("\n") + "\n")
            lines.takeLast(MAX_UI_LINES - 1).asReversed().map { l ->
                val tab = l.indexOf('\t')
                if (tab < 19) l else {
                    val d = l.substring(0, tab)
                    "${d.substring(8, 10)}-${d.substring(5, 7)} ${d.substring(11)}  ${l.substring(tab + 1)}"
                }
            }
        }
    } catch (_: Exception) { emptyList() }

    override fun onCleared() {
        disconnect()
        etiquetas.cerrar()
        logWriter.shutdown()
        super.onCleared()
    }

    init {
        nubeEstado()
        iniciarNube()
        _trazaActiva.value = traza.activa
        appendToFile(System.currentTimeMillis(), "Usuario al abrir: ${nube.nombre ?: nube.email.ifBlank { "sin usuario" }}")
    }

    private companion object {
        const val MAX_UI_LINES = 60
        const val MAX_FILE_LINES = 2000
    }
}
