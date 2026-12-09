# Prueba de datos compartidos (sin Android, sin internet)
`mock.py` imita Supabase (login + tabla billmon_kv con la regla "una hora más vieja no pisa"). `NubeTest.kt` simula varios teléfonos
con el código REAL de `Nube.kt` / `NubeHttp.kt` / `MdaStore.kt` y comprueba que quedan con los mismos datos.

    S=<repo>/fase3-android-monitor/app/src/main/java/cl/reabill/monitor
    kotlinc -cp orgjson.jar ../advance_test/Stubs.kt NubeStubs.kt NubeStubs2.kt BC.kt NubeTest.kt $S/Nube.kt $S/NubeHttp.kt $S/MdaStore.kt \
      $S/Interfaz.kt $S/Accounting.kt $S/AccountingData.kt $S/Backup.kt $S/WeeklyImport.kt $S/DemoClient.kt $S/ValidatorClient.kt \
      $S/EbdsClient.kt $S/AdvanceClient.kt -include-runtime -d n.jar
    python3 mock.py 8765 &
    java -cp n.jar:orgjson.jar cl.reabill.monitor.NubeTestKt http://127.0.0.1:8765
