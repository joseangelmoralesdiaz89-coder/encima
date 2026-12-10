# Encima — pásamelo por encima

App Android **nativa** (Java, sin librerías, sin Python, sin anuncios, sin internet) para pasar archivos, apps y mensajes
entre teléfonos cercanos, estilo Zapya pero cifrada y con relevo en cadena. Cada instalación es una persona con perfil.

## Qué trae
- **Todo automático, sin IP ni claves**: los teléfonos se encuentran solos (balizas rápidas con respuesta + barrido de la red local) y se conectan.
- **Crear grupo / Unirse a grupo** (como Zapya): CREAR hace un grupo Wi-Fi con nombre propio de Encima; UNIRSE lo busca y te conecta con un toque, sin escribir clave. Si el teléfono no lo permite, cae a una zona Wi-Fi normal.
- **Amigos**: registra a alguien con ⭐ y escríbele después aunque no esté cerca; el mensaje espera hasta 7 días y se entrega cuando se encuentren.
- **Perfil**: nombre, estado, avatar/foto. ID = hash de tu clave pública (no se puede suplantar).
- **Enviar / Recibir** archivos y APKs con progreso y reanudación; compartir apps instaladas (incluida Encima misma).
- **Inspector de APKs**: Compatible / Actualizar / No compatible (versión, ABI, firma, splits). Instala .apk y bundles .apks.
- **Apps del amigo** con icono y etiqueta Compatible / Actualizar / No compatible para tu teléfono antes de descargar.
- **Chat**: general (público), privado y grupos (hasta 10), con relevo; privados y grupos cifrados de extremo a extremo; avisos cuando no tienes Encima abierta.
- **Bandeja de entrada**: espacio, categorías (App, Galería, Video, Música, Archivos), historial, abrir/guardar/instalar.
- **Voz** de grupo (WebRTC, cifrada) por red local. **Jugadas**: automatizaciones offline tipo Zapier.
- **Cifrado**: todo el tráfico entre teléfonos va por canal ECDH efímero firmado + AES-256-GCM.

## Estructura
```
app/src/main/java/com/encima/core/   motor (Crypto, Chan, Node, Net, Files, Apk, Rules, Calls, Api)  -> probado en el JDK
app/src/main/java/com/encima/app/    capa Android (MainActivity, NodeService, AndroidHost, Installer, Saver)
app/src/main/assets/web/index.html   pantalla
test/                                T1 (cifrado), T2 (relevo, archivos, inspector, jugadas) + run.sh
.github/workflows/build-apk.yml      compila y publica Releases/latest/download/encima.apk
subir.sh · bajar-apk.sh              dos comandos cortos para Termux
```

## Límites reales
- Un chip Wi-Fi no hace hotspot y cliente a la vez: el relevo guarda y lleva los mensajes de un tramo al siguiente.
- Mensajes a la difusión (*) son públicos (firmados, no secretos). Directos: cifrados si ya tienes la clave del contacto.
- Voz: solo con enlace local directo; si el puente se aleja, se reengancha sola.
- Persistencia: archivo JSON atómico (no SQLite). Respaldo = botón Exportar.
