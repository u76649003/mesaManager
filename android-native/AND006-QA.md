# AND-006 · Direct físico con datos ficticios

Usar un proyecto local desechable y sus credenciales locales. Para probar
por USB, configurar en local.properties la URL local del emulador
`http://10.0.2.2:54321`, ejecutar `adb reverse tcp:54321 tcp:54321` y compilar
`./gradlew -Pdirect.adbReverse=true :app:assembleDirectDebug`. El puerto es
un ejemplo. Comprobar en el BuildConfig generado solo la línea SUPABASE_URL.
Direct debe usar 127.0.0.1 con el mismo puerto. Play conserva su URL. El modo
USB rechaza URL alojadas. Sin el parámetro ambas variantes conservan la URL
configurada. Retirar el túnel de prueba con `adb reverse --remove tcp:54321`.

1. Con las migraciones locales hasta 20261217010000, comprobar que el personal
   activo lee el nombre en Ajustes y solo owner y manager pueden modificarlo.
   Probar el reintento sin red y al recuperar la conexión. Un fallo de catálogos
   se distingue del de ui_get_settings. La descarga del modelo es independiente.
2. En Agenda, elegir el 17 de diciembre de 2026 y preparar en Terraza una mesa
   con etiqueta 6 y tres plazas. Al tocarla comprobar que Personas pasa de 2 a 3.
   Bajar a 1 y elegir hora. Debe mantenerse en 1. Deseleccionar y elegir otra
   mesa, verificar las plazas y cambiar de zona. No debe quedar la mesa anterior.
   Probar también el acceso con mesa preseleccionada desde Servicio.
3. Para varias mesas usar un grupo activo exacto. Sin grupo debe avisar antes
   del alta. El color representa el estado actual. Probar una mesa con una
   reserva solapada, verificar el rechazo y repetir a otra hora. No enviar el
   alta dos veces si se pierde la respuesta. Recargar Agenda y verificar filas.
4. Sin mesa ni grupo no debe aparecer Sentar habilitado. Con mesa disponible,
   confirmar, sentar y completar. Repetir con mesa bloqueada. Reintentar debe
   releer la semana sin repetir la escritura. Comprobar los filtros y el día.

## Hablar en primer plano

Probar Direct y Play con el modelo disponible en un dispositivo Android 11 o posterior.
Conservar el reconocedor y sintetizador predeterminados del sistema. Anotar versión,
ABI, proveedor de voz, hora del evento y estado de la pantalla. Usar datos ficticios.

Con el proveedor automático y el GGUF verificado, Ajustes debe indicar que el archivo
está disponible. Abrir Hablar sin pulsar el micrófono debe mantener «En espera»
y no iniciar JNI. Tras conceder permiso, pulsar el micrófono y comprobar «IA local»
solo después de que termine la carga. Para verificar el fallo en un dispositivo
de pruebas con CPU incompatible, comprobar que el archivo sigue disponible y
aparece «El archivo está disponible, pero el modelo local no pudo iniciarse.»
incluso si pasa a Básico u Ollama. Salir de Hablar debe limpiar el aviso.
En JVM, LocalModelStartupTest simula carga fallida, error de enlace y cancelación.

1. Comprobar los servicios predeterminados con `adb shell settings get secure voice_recognition_service`
   y `adb shell settings get secure tts_default_synth`. Verificar dictado y respuesta audible
   en español desde la app y ausencia de bloqueos AppsFilter para esos servicios en logcat.
   El manifiesto declara las consultas por acción. Una consulta no instala un motor ausente.
2. Denegar y conceder el micrófono. La concesión y el retorno a Hablar deben quedar en reposo.
   Pulsar el micrófono para cada turno.
3. Repetir cada fila con Inicio, bloqueo físico y cambio de pestaña. Volver de inmediato
   y repetir esperando 30 segundos antes de volver.

| Fase al interrumpir | Cómo provocarla | Comprobación tras salir |
| --- | --- | --- |
| Escucha | Pulsar y mantener silencio o dictar parcialmente | Se cierra la grabación y se descarta el parcial |
| Carga | Primera pulsación en frío antes de init OK | La carga se cancela y la sesión asignada se libera |
| Inferencia | Preguntar por mesas libres y esperar generate en logcat | Cesa la decodificación, sin respuesta ni ejecución tardía |
| Respuesta | Interrumpir una frase larga audible | Se corta la locución y no se reactiva la escucha |

4. Contrastar el reloj del evento con dumpsys audio, appops RECORD_AUDIO de la app **y del motor**,
   y logcat LlamaJni. Distinguir grabaciones activas de entradas históricas. Comprobar
   `free: session released` para cada sesión asignada cuando termine la llamada nativa.
   Repetir diez veces con retorno rápido para detectar bloqueos, ANR o cierres.
5. Tras volver, observar 30 segundos sin tocar. No debe haber escucha, calentamiento,
   nueva respuesta ni audio. Una pulsación nueva debe admitir una consulta completa.
   Confirmar que no se conservan acciones pendientes tras salir.

La cancelación nativa es cooperativa. La liberación espera fuera del hilo principal a que
llama.cpp devuelva el control. Una operación remota ya aceptada no se revierte al cancelar.
