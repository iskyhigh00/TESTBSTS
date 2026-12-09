# Prueba local de AdvanceClient / FirmwareFile (sin Android)
Compila el `AdvanceClient.kt`, `FirmwareFlasher.kt` y `EbdsClient.kt` REALES contra un `UsbSerialManager` falso que responde con las
tramas de las capturas. No necesita Android SDK: solo `kotlinc` (2.0.x) y Java. Verifica, entre otras cosas, que las 50 tramas de
la carga de bill-set que arma el cliente son **idénticas byte a byte** a las que envía STS.

1. `python3 -I make_tables.py <carpeta con los .pcapng>` genera `antes.txt despues.txt ident.txt ack.txt flash.txt` (no se versionan: llevan seriales).
2. Desde esa carpeta:

       S=<repo>/fase3-android-monitor/app/src/main/java/cl/reabill/monitor
       # org.json: https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar  (se guarda como orgjson.jar)
       kotlinc -cp orgjson.jar Stubs.kt Test.kt FlashTest.kt BackupTest.kt WeeklyTest.kt LabelTest.kt InterfazTest.kt $S/Interfaz.kt $S/ModoEncendido.kt $S/AccountingData.kt $S/LabelModel.kt $S/MdaOcr.kt $S/LabelProtocol.kt $S/DemoClient.kt $S/Backup.kt $S/WeeklyImport.kt \
         $S/AdvanceClient.kt $S/ValidatorClient.kt $S/EbdsClient.kt $S/FirmwareFlasher.kt -include-runtime -d t.jar
       BIN=<ruta>/403_SCN83_CLP.BIN java -cp t.jar:orgjson.jar cl.reabill.monitor.TestKt

También prueba la lógica del respaldo JSON (`Backup.kt`). Nota: no prueba `UsbSerialManager` real, `MonitorViewModel` ni la UI (dependen del SDK de Android; solo los compila la CI).
