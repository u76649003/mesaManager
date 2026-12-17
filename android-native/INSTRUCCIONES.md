# Compilar e instalar MesaManager Android nativo

## Requisitos
- Android Studio Ladybug (2024.2) o superior
- JDK 17
- Android SDK 35
- **NDK 27.0.12077973** y **CMake 3.22.1** (SDK Manager → SDK Tools)

## Código fuente de llama.cpp (submódulo)
La IA local usa llama.cpp compilado con el NDK. Es un submódulo git fijado a un tag:
```bash
git config --global core.longpaths true   # solo Windows: rutas largas en llama.cpp/ui
git submodule update --init android-native/app/src/main/cpp/llama.cpp
```

## Configurar credenciales
Crear `android-native/local.properties` (NO commitear):
```
supabase.url=https://XXXX.supabase.co
supabase.anon_key=eyJh...
```

## Compilar
Hay dos sabores de distribución (AND-006):

| Sabor | Para | Modelo del asistente | Comando |
|---|---|---|---|
| `play` | Google Play (.aab) | paquete Play Asset Delivery `ai_model`, *fast-follow* | `./gradlew :app:bundlePlayRelease` |
| `direct` | APK fuera de Play | dentro de los assets del APK (~640 MB más) | `./gradlew :app:assembleDirectRelease` |

Las builds *release* ejecutan antes `:ai_model:fetchAiModel`, que descarga
`tinyllama-1.1b-chat-v1.0.Q4_K_M.gguf` (638 MB) en `ai_model/src/main/assets/models/`
y comprueba su SHA-256. El GGUF nunca se commitea (está en `.gitignore`).

APK de prueba (sin modelo salvo que se haya ejecutado `fetchAiModel`):
```bash
cd android-native
./gradlew assembleDirectDebug     # app/build/outputs/apk/direct/debug/
```

La primera compilación tarda varios minutos (compila llama.cpp para cada ABI).
ABIs por defecto: `arm64-v8a`, `armeabi-v7a`. Para emulador x86_64:
```bash
./gradlew -Pllama.abis=arm64-v8a,armeabi-v7a,x86_64 assembleDirectDebug
```

Probar Play Asset Delivery en local (sin subir a Play):
```bash
./gradlew :app:bundlePlayRelease
bundletool build-apks --bundle=app/build/outputs/bundle/playRelease/app-play-release.aab \
  --output=app.apks --local-testing
bundletool install-apks --apks=app.apks
```

## IA local sin conexión (llama.cpp)
No hay pantalla de descarga ni selector de modelo: el modelo llega con la instalación.
1. **Play Store**: Google Play descarga el paquete `ai_model` justo después de instalar.
   Si se abre el asistente antes de que termine, se muestra «Preparando el asistente… X%».
2. **APK directo**: en el primer arranque la app copia el GGUF de los assets a
   almacenamiento interno (`noBackupFilesDir/models`, llama.cpp necesita una ruta de
   fichero). Durante la copia también se ve «Preparando el asistente… X%».
3. Con el modelo listo, el asistente (botón de micrófono flotante en todas las pantallas)
   usa: voz → STT → llama.cpp local → herramientas → TTS, **también en modo avión**.
   Orden de proveedores: local → Ollama → NLP regex.

El estado del modelo (nombre, versión GGUF, tamaño, origen) está en Ajustes → Asistente de voz.

Para que **todo** el flujo de voz funcione sin red, el dispositivo debe tener instalados
los paquetes offline de español: reconocimiento de voz (Ajustes de Google → Voz →
Reconocimiento de voz sin conexión → Español) y voz TTS (Ajustes → Texto a voz → Google →
Instalar datos de voz → Español). La app no fuerza `EXTRA_PREFER_OFFLINE` para no romper
dispositivos sin el paquete; Android usa el reconocimiento offline automáticamente sin red.

Nota: la librería arm64 requiere ARMv8.2 (dotprod+fp16, móviles 2018+). En CPUs ARMv8.0
la app detecta la falta de soporte y usa Ollama / NLP regex sin cerrarse.

### Tests
```bash
./gradlew :app:testPlayDebugUnitTest                   # JVM: prompts, modelo, ajustes
adb push tinyllama-1.1b-chat-v1.0.Q4_K_M.gguf /data/local/tmp/
./gradlew -Pllama.abis=x86_64 :app:connectedDirectDebugAndroidTest   # inferencia real en emulador
```

## Instalar en dispositivo/emulador
```bash
adb install app/build/outputs/apk/direct/debug/app-direct-debug.apk
```

## applicationId debug
`com.mesamanager.native_app.debug` — se instala junto al APK de Capacitor sin conflicto.
