# PedroMoviePR

Reproductor IPTV para Android y Android TV con listas M3U y cuentas Xtream Codes. Viene sin contenido: agregas tus propias fuentes.

## Catálogo TMDB + torrents
- Tendencias, populares, estrenos y mejor valoradas de películas y series, más búsqueda
- Toca un título y la app busca sus torrents en tus add-ons de Stremio (Torrentio, Comet, MediaFusion…) a la vez y reproduce el mejor directo
- Prefiere latino, si no hay busca español de España y al final inglés; con suficientes seeders y de tamaño razonable; si uno no arranca, prueba solo el siguiente
- Guarda las búsquedas 30 minutos y no espera a los add-ons lentos
- Busca también en páginas de torrents, sin add-on: Cinecalidad, MejorTorrent, Wolfmax4k, BestTorrents, Peerflix (DonTorrent…), Knaben (1337x, TPB, TorrentGalaxy…), The Pirate Bay, YTS y EZTV
- Al buscar un texto, el botón «🧲 Buscar en todas las páginas» busca lo que escribiste tal cual
- En series eliges temporada y episodio; mantén presionado para ver la lista completa de torrents (calidad, tamaño, seeders)
- Calidad automática configurable (4K, 1080p o 720p) en ⚙ Ajustes
- También busca el título en tus listas M3U / Xtream
- Necesita tu clave gratuita de TMDB (se pide la primera vez)

## Listas latinas en Telegram (📡)
- Agregas canales públicos de Telegram (@canal o t.me/canal) y la app lee sus mensajes por la vista web, sin cuenta ni login
- Encuentra enlaces M3U, enlaces Xtream (get.php / player_api.php) y cuentas escritas como texto (Host / Usuario / Clave)
- Prueba cada lista sola: si funciona, cuántos canales tiene y cuántos son latinos; en Xtream muestra si está activa y cuándo vence
- Filtro «Solo latinas», búsqueda dentro de los resultados y cantidad de mensajes a leer (≈40 a ≈600 por canal)
- Un toque la agrega a Mis fuentes y la abre; los archivos .m3u adjuntos se abren en Telegram
- **Conectar mi Telegram**: entras con tu cuenta (número + código) y busca en TODOS tus chats, grupos y canales, también los privados; baja los archivos .m3u adjuntos y los agrega a Mis fuentes
- **Descubrir canales**: busca canales públicos nuevos en todo Telegram (iptv latino, m3u latino…) y lee sus listas sin unirte
- Necesita tu api_id y api_hash gratis de my.telegram.org (API development tools), se piden una sola vez
- «Listas abiertas»: listas gratuitas de iptv-org en español y por país (Puerto Rico, México, RD, Colombia…)

## Torrents en el player
- Motor libtorrent integrado: reproduce mientras descarga, sin apps externas
- Baja primero el inicio y el final del video para arrancar rápido; si adelantas, prioriza las piezas de ese punto
- Muestra velocidad, peers y porcentaje; al salir borra lo descargado
- Si el add-on usa Real-Debrid / TorBox, los enlaces directos se reproducen tal cual
- También puedes pegar un enlace `magnet:` en «Reproducir un enlace»

## Player (Media3 / ExoPlayer)
- Botón de idioma que muestra el audio actual (ESP, ENG, DUB…) y lista todas las pistas
- Subtítulos internos, de OpenSubtitles, por enlace o archivo `.srt` / `.vtt`, con sincronía guardada por título
- Si el audio no es español y el video no trae subtítulos en español, los busca solos en OpenSubtitles
- Velocidad de reproducción (0.5x a 2x), calidad automática o manual, ajustar / zoom / estirar
- Velocidad de descarga debajo del indicador de carga
- Anterior / siguiente, lista del grupo, cambio de canal con arriba/abajo del control
- Continuar viendo con Reanudar, Reiniciar, siguiente episodio y "ver en otra fuente"
- Descargas de películas (MP4/MKV) e info técnica del stream

## Compilar
GitHub Actions compila el APK en cada push a `main` y lo publica en **Releases**.
