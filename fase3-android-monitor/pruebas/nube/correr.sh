#!/bin/bash
# Compila y corre la prueba de datos compartidos contra el Supabase falso (mock.py). Uso: bash correr.sh <carpeta con kotlinc/ y orgjson.jar>
KT=${1:?carpeta del compilador}; D=$(cd "$(dirname "$0")" && pwd); S=$D/../../app/src/main/java/cl/reabill/monitor
T=$(mktemp -d); cp $D/../advance/Stubs.kt $D/*.kt $D/mock.py $T/; cd $T
$KT/kotlinc/bin/kotlinc -cp $KT/orgjson.jar Stubs.kt NubeStubs.kt NubeStubs2.kt NubeStubs3.kt NubeStubs4.kt BC.kt NubeTest.kt $S/Nube.kt $S/NubeHttp.kt $S/MdaStore.kt $S/EtqStore.kt $S/CfgStore.kt $S/RevStore.kt $S/TrabStore.kt $S/CambiosStore.kt $S/UsuariosStore.kt $S/MaquinasStore.kt $S/RegistrosStore.kt $S/AutoresPendientesStore.kt $S/Permisos.kt $S/PermisosStore.kt $S/BsStore.kt $S/FirmwareFlasher.kt $S/SoftwareAprobado.kt $S/Diagnostico.kt $S/Aviso.kt $S/LabelModel.kt $S/Interfaz.kt $S/ModoEncendido.kt $S/Accounting.kt $S/AccountingData.kt $S/Backup.kt $S/WeeklyImport.kt $S/DemoClient.kt $S/ValidatorClient.kt $S/EbdsClient.kt $S/AdvanceClient.kt -include-runtime -d n.jar 2>&1 | grep -i "error" && exit 1
python3 mock.py 8765 & P=$!; sleep 1
java -cp n.jar:$KT/orgjson.jar cl.reabill.monitor.NubeTestKt http://127.0.0.1:8765 2>&1 | grep -v JAVA_TOOL | tail -${2:-30}; R=${PIPESTATUS[0]}; kill $P; exit $R
