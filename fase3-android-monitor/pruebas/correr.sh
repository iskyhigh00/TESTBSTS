#!/bin/bash
# Corre todas las pruebas de lógica que no necesitan Android ni capturas reales. Uso: bash pruebas/correr.sh <carpeta con kotlinc/ y orgjson.jar>
set -u
KT=${1:?indica la carpeta que contiene kotlinc/ y orgjson.jar}
D=$(cd "$(dirname "$0")" && pwd); S=$D/../app/src/main/java/cl/reabill/monitor; T=$(mktemp -d); fallas=0
corre() { # nombre, clase, fuentes...
  local n=$1 c=$2; shift 2
  $KT/kotlinc/bin/kotlinc -cp $KT/orgjson.jar "$@" -include-runtime -d $T/$n.jar 2>&1 | grep -i "error:" && { echo "COMPILACIÓN FALLÓ: $n"; fallas=$((fallas+1)); return; }
  out=$(java -cp $T/$n.jar:$KT/orgjson.jar $c 2>&1); rc=$?; out=$(echo "$out" | grep -v JAVA_TOOL)
  [ $rc -ne 0 ] && { echo "$out" | tail -5; echo "FALLÓ (salida $rc): $n"; fallas=$((fallas+1)); return; }
  [ "$(echo "$out" | grep -c '^OK')" -eq 0 ] && { echo "FALLÓ (ninguna comprobación corrió): $n"; fallas=$((fallas+1)); return; }
  echo "$out" | grep -q FALLA && { echo "$out" | grep FALLA; echo "FALLÓ: $n"; fallas=$((fallas+1)); return; }
  echo "OK: $n ($(echo "$out" | grep -c '^OK') comprobaciones)"
}
A=$D/advance
corre mdaocr cl.reabill.monitor.MdaOcrTestKt $A/MdaOcrTest.kt $S/MdaOcr.kt $S/WeeklyImport.kt
corre modo cl.reabill.monitor.ModoTestKt $A/Stubs.kt $A/ModoTest.kt $S/ModoEncendido.kt $S/Diagnostico.kt $S/AdvanceClient.kt $S/ValidatorClient.kt $S/EbdsClient.kt $S/Interfaz.kt $S/AccountingData.kt $S/FirmwareFlasher.kt $S/SoftwareAprobado.kt
corre puro cl.reabill.monitor.PuroTestKt $A/Stubs.kt $A/PuroTest.kt $A/ResumenCsvTest.kt $S/ResumenCsv.kt $A/UsoTest.kt $S/Uso.kt $A/BackupTest.kt $A/WeeklyTest.kt $A/LabelTest.kt $A/InterfazTest.kt $S/Interfaz.kt $S/AccountingData.kt $S/LabelModel.kt $S/MdaOcr.kt $S/LabelProtocol.kt $S/DemoClient.kt $S/Backup.kt $S/WeeklyImport.kt $S/AdvanceClient.kt $S/ValidatorClient.kt $S/EbdsClient.kt $S/FirmwareFlasher.kt $S/SoftwareAprobado.kt $S/Diagnostico.kt $S/ModoEncendido.kt
if bash $D/nube/correr.sh $KT 400 2>&1 | grep -q "NUBE OK"; then echo "OK: nube (servidor Supabase simulado)"; else echo "FALLÓ: nube"; fallas=$((fallas+1)); fi
echo "---"; [ $fallas -eq 0 ] && echo "TODO EN ORDEN" || echo "$fallas grupo(s) con fallas"; exit $fallas
