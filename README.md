# DriveDeck

Tu propio "Android Auto" en la pantalla del carro, con **todas** las apps de tu celular.

DriveDeck corre en tu celular Android y usa la pantalla del carro (las que traen QDLink o CarbitLink, como las de Geely) como una tablet: Maps o Waze en grande, tu música, y cualquier app que tengas instalada, no solo las que permite Android Auto.

<p align="center">
  <img src="docs/screenshots/drivedeck-inicio.png" alt="Inicio de DriveDeck: Maps, música y clima en la pantalla del carro" width="100%" />
</p>
<p align="center">
  <img src="docs/screenshots/drivedeck-dividida.png" alt="Pantalla dividida: YouTube y Maps lado a lado" width="49%" />
  <img src="docs/screenshots/drivedeck-apps.png" alt="Menú de apps con buscador y las que más usas" width="49%" />
</p>
<p align="center"><sub>Geely Emgrand 2025 (QDLink) con un POCO F8 Ultra.</sub></p>

## Descarga

Descarga **DriveDeck.apk** de la [última versión](../../releases/latest). Al abrirlo en el celular, Android pide una vez permiso para instalar apps de esa fuente; si Play Protect avisa, toca "Instalar de todos modos" (sale porque no viene de la Play Store). La app busca actualizaciones sola.

## Qué hace

- **Maps o Waze en grande**, con una barra a la izquierda y a la derecha la música, el clima y la batería del celular.
- **Música con portada** (Spotify, YouTube Music, Amazon Music…): pausa y cambia de canción desde la pantalla. Recuerda la última canción.
- **Cualquier app del celular**: YouTube, Facebook, Instagram, TikTok, Uber Driver, juegos… Con buscador y las que más usas arriba. Las apps verticales se acomodan en horizontal cuando la app lo permite.
- **Pantalla dividida**: dos apps lado a lado, con divisor ajustable.
- **Comandos de voz** (botón del micrófono): "abre Spotify", "navega a…", "siguiente canción", "pausa", "llama a…", "lee el mensaje", "responde". Mantenlo presionado para abrir Gemini.
- **Notificaciones en la pantalla** (WhatsApp y otros chats), leídas en voz alta y con respuesta por voz.
- **Llamadas de WhatsApp** y otras apps con botones para contestar o colgar. La pantalla de llamada del teléfono se queda en el celular (el carro ya la muestra por Bluetooth).
- **Rutas al carro**: si Uber, DiDi, InDrive o WhatsApp abren una ruta en Maps o Waze, se pasa sola a la pantalla del carro.
- **Al volver a subirte** se abre la app que tenías y sigue la música, si iba sonando.
- **También trae Android Auto**: si lo prefieres, puedes seguir usando Android Auto en la pantalla del carro, como en AA Bridge (necesita activar el modo de desarrollador de Android Auto).
- **Pantalla más oscura de noche** y **avisos** si el celular se calienta o se queda sin batería.

## Qué necesitas

- Un celular Android 11 o más nuevo (el ayudante usa la depuración inalámbrica, que llegó en Android 11).
- Un carro cuya pantalla tenga QDLink o CarbitLink (EasyConnection).
- Un cable USB de datos.
- Wi‑Fi (o el hotspot de otro celular) para encender el "ayudante" la primera vez y después de reiniciar el celular.

## ¿Funciona en mi carro?

DriveDeck usa la misma conexión con el carro que AA Bridge, así que debería funcionar en las mismas pantallas con QDLink o CarbitLink. Usuarios de AA Bridge las han reportado en carros **Geely, Chery, Changan, BAIC y Livan**.

- **Probado con DriveDeck:** Geely Emgrand 2025 (QDLink).
- **En los demás:** la conexión y Android Auto deberían ir igual. Lo nuevo de DriveDeck (apps del carro, pantalla dividida, tablero) se acomoda al tamaño de cada pantalla, pero solo se ha probado en el Emgrand.

¿Lo probaste en otro carro? Abre un [issue](../../issues) con tu carro, tu celular y cómo te fue, y lo agregamos a la lista.

## Cómo se usa

1. Instala DriveDeck y ábrelo. Un asistente te guía paso a paso: permisos, acceso a notificaciones (para la música y los mensajes) y encender el ayudante.
2. Conecta el celular al carro con el cable USB. Si el celular pregunta, elige DriveDeck y "Siempre".
3. La pantalla del carro muestra DriveDeck. Las apps corren en tu celular.

Si reinicias el celular, el ayudante vuelve a encenderse solo en cuanto haya Wi‑Fi (en Xiaomi, permite el «Inicio automático» de DriveDeck).

## Límites conocidos

- **Netflix, Disney+, Max, Crunchyroll** y apps con protección anticopia se ven en negro (se oyen, pero no se ven). Android no deja copiar su imagen a otra pantalla.
- **DiDi Conductor** se queda en vertical: la app le pide a Android no girarse. Uber Driver sí llena la pantalla.
- La barra de llamada que dibuja el estéreo del carro no se puede quitar; durante una llamada las apps bajan para que no las tape.
- Probado en un Geely Emgrand 2025 (QDLink) con un POCO F8 Ultra (HyperOS). En otros carros y celulares puede variar: si lo pruebas, abre un [issue](../../issues) con tu carro, tu celular y cómo te fue.

Úsala con responsabilidad: configura todo antes de arrancar y no te distraigas manejando.

## Compilar

Necesita JDK 17 y el Android SDK.

```bash
./gradlew assembleDebug
```

Las versiones release se firman solo si existe `keystore.properties` (storeFile, storePassword, keyAlias, keyPassword) en la raíz del proyecto. Está en .gitignore.

## Créditos

Basado en [AA Bridge](https://github.com/alimorgaan/AA-Bridge) de Ali Morgaan, que a su vez se basa en [CarAALink](https://github.com/JObersi10/CarAALink) de JObersi10. El certificado de unidad principal de Android Auto viene de aasdk, ver [PROVENANCE.md](app/src/main/assets/aa/PROVENANCE.md).

## Licencia

GPL-3.0, ver [LICENSE](LICENSE).

Android Auto es una marca de Google LLC. DriveDeck no está afiliado a Google, Geely ni a los fabricantes de QDLink o CarbitLink.
