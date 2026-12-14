# Compilar e instalar MesaManager Android nativo

## Requisitos
- Android Studio Ladybug (2024.2) o superior
- JDK 17
- Android SDK 35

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

## Instalar en dispositivo/emulador
```bash
adb install app/build/outputs/apk/debug/app-debug.apk
```

## applicationId debug
`com.mesamanager.native_app.debug` — se instala junto al APK de Capacitor sin conflicto.
