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

## Compilar APK de prueba
```bash
cd android-native
./gradlew assembleDebug
```
APK generada en: `app/build/outputs/apk/debug/app-debug.apk`

La primera compilación tarda varios minutos (compila llama.cpp para cada ABI).
ABIs por defecto: `arm64-v8a`, `armeabi-v7a`. Para emulador x86_64:
```bash
./gradlew -Pllama.abis=arm64-v8a,armeabi-v7a,x86_64 assembleDebug
```

## IA local sin conexión (llama.cpp)
1. Ajustes → Asistente IA → elegir modelo (por defecto Qwen2.5 0.5B, ~470 MB) → Descargar.
   La descarga se reanuda si se corta y se verifica con SHA-256.
2. "Probar modelo" ejecuta una inferencia offline y muestra la latencia.
3. Con el modelo descargado, Hablar usa: voz → STT → llama.cpp local → herramientas → TTS,
   sin red. Orden de proveedores: local → Ollama → NLP regex.

Para que **todo** el flujo de voz funcione sin red, el dispositivo debe tener instalados
los paquetes offline de español: reconocimiento de voz (Ajustes de Google → Voz →
Reconocimiento de voz sin conexión → Español) y voz TTS (Ajustes → Texto a voz → Google →
Instalar datos de voz → Español). La app no fuerza `EXTRA_PREFER_OFFLINE` para no romper
dispositivos sin el paquete; Android usa el reconocimiento offline automáticamente sin red.

Nota: la librería arm64 requiere ARMv8.2 (dotprod+fp16, móviles 2018+). En CPUs ARMv8.0
la app detecta la falta de soporte y usa Ollama / NLP regex sin cerrarse.

### Tests
```bash
./gradlew :app:testDebugUnitTest                       # parser de tool-calls / prompts (JVM)
adb push qwen2.5-0.5b-instruct-q4_k_m.gguf /data/local/tmp/
./gradlew -Pllama.abis=x86_64 :app:connectedDebugAndroidTest   # inferencia real en emulador
```

## Instalar en dispositivo/emulador
```bash
adb install app/build/outputs/apk/debug/app-debug.apk
```

## applicationId debug
`com.mesamanager.native_app.debug` — se instala junto al APK de Capacitor sin conflicto.
