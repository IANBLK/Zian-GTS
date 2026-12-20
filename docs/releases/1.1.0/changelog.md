# Zian GTS 1.1.0 — 2026-12-19

Market operations are now journaled (append-only with checksums and checkpoints) on SQLite storage, and the market fails closed into read-only mode if the journal is damaged. Pokémon bought back by their seller are reconciled by UUID on login. Added an in-game editor and hot reload for the market limits (`market.json`), automatic return of expired listings, bounded history pages and explicit permission requirements on every `/ZianGTS` command. AveCoins failures are now reported as failures. Layout fixes and fully translated texts. Review fixes included.

Requires **Zian Core** (`ziancore`) on client and server: it provides the SQLite driver, so the jar is much smaller. Built for NeoForge 21.1.268 with updated dependencies.

## Español

El mercado guarda sus operaciones en un diario (solo añadir, con sumas de control y puntos de control) sobre SQLite y, si el diario se daña, pasa a solo lectura en vez de seguir. Los Pokémon recomprados por su vendedor se concilian por UUID al entrar. Nuevo editor en el juego y recarga en caliente de los límites del mercado (`market.json`), devolución automática de anuncios caducados, páginas de historial acotadas y permisos explícitos en todos los comandos de `/ZianGTS`. Los fallos de AveCoins se informan como fallo. Correcciones de interfaz y textos totalmente traducidos.

Requiere **Zian Core** (`ziancore`) en cliente y servidor: aporta el driver SQLite y el jar pesa mucho menos. Compilado para NeoForge 21.1.268 con dependencias actualizadas.

## Installation / Instalación

Minecraft 1.21.1 · NeoForge 21.1.268 · Java 21. Install the same mod version on client and server, together with Zian Core (required on both sides). Back up your world before upgrading; replace the old JAR instead of keeping both copies.

Instala la misma versión en cliente y servidor, junto con Zian Core (obligatorio en ambos). Haz copia del mundo antes de actualizar; sustituye el JAR antiguo en vez de conservar ambos.
