package cl.reabill.monitor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Escritura de firmware / bill-set por USB. Sin estado propio: el ViewModel le pasa lo que necesita. */
class Flasheo(
    private val usb: UsbSerialManager,
    private val step: (String, Int) -> Unit,
    private val addLog: (String) -> Unit,
    private val desconectar: () -> Unit,
    private val mei: () -> ValidatorClient?,
    private val firmwareApp: () -> String
) {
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

    private suspend fun runFlashAdvance(f: FirmwareFile, normal: Boolean): String? {
        val io = Dispatchers.IO
        if (normal) {
            step("Pasando a modo descarga", 0)
            val old = usb.openName()
            val adv = mei() as? AdvanceClient ?: return "El equipo no está conectado como SC Advance."
            val e0 = withContext(io) { adv.beginDownload() }
            if (e0 != null) return e0
            usb.close(); desconectar()
            if (!awaitReenum(old, 20000)) return "El equipo no volvió en modo descarga (respuesta a 0A: ${adv.lastBeginResp.ifEmpty { "ninguna" }}). Tenía la aplicación ${firmwareApp()}."
            delay(800)
        } else {
            usb.close(); desconectar()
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

    suspend fun runFlash(f: FirmwareFile, normal: Boolean): String? {
        if (f.kind == FirmwareFile.KIND_ADVANCE || f.kind == FirmwareFile.KIND_SOFTWARE) return runFlashAdvance(f, normal)
        val io = Dispatchers.IO
        if (normal) {
            step("Pasando a modo descarga", 0)
            val old = usb.openName()
            withContext(io) {
                usb.resetEndpoints(1)
                usb.transact(FirmwareFlasher.enterDownload, UsbSerialManager.ANY_STX, 1500, 1500)
            }
            usb.close(); desconectar()
            if (!awaitReenum(old, 20000)) return "El equipo no volvió en modo descarga."
            delay(1500)
        } else {
            usb.close(); desconectar()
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
}
