# PedroMoviePR

Reproductor IPTV para Android y Android TV con listas M3U y cuentas Xtream Codes. Viene sin contenido: agregas tus propias fuentes.

## Catálogo TMDB
- Tendencias, populares, estrenos y mejor valoradas de películas y series, más búsqueda
- Al elegir un título lo busca en tus sitios web (plantilla de búsqueda por sitio, por defecto `/?s={q}`) o en tus listas M3U / Xtream
- Necesita tu clave gratuita de TMDB (se pide la primera vez)

## Sitios web
- Navegador integrado para los sitios de streaming que tú agregues (la app no trae ninguno)
- Bloquea anuncios, ventanas emergentes y redirecciones
- Detecta el video de la página (HLS, DASH, MP4) y lo abre en el player con sus headers y cookies
- Cursor manejado con el control remoto en Android TV

## Player (Media3 / ExoPlayer)
- Botón de idioma que muestra el audio actual (ESP, ENG, DUB…) y lista todas las pistas
- Subtítulos internos, por enlace o archivo `.srt` / `.vtt`, con sincronía guardada por título
- Velocidad de reproducción (0.5x a 2x), calidad automática o manual, ajustar / zoom / estirar
- Velocidad de descarga debajo del indicador de carga
- Anterior / siguiente, lista del grupo, cambio de canal con arriba/abajo del control
- Continuar viendo con Reanudar, Reiniciar, siguiente episodio y "ver en otra fuente"
- Descargas de películas (MP4/MKV) e info técnica del stream

## Compilar
GitHub Actions compila el APK en cada push a `main` y lo publica en **Releases**.
