# Zian GTS

**Requires Zian Core** (`ziancore`) on client and server. / **Requiere Zian Core** en cliente y servidor.

**Language notice:** The current in-game interface, preset dialogues and administrator messages are primarily Spanish. English localization is incomplete. The English guide explains the controls and includes their Spanish button names. Changing Minecraft to English does not translate administrator-written NPC names, dialogues or configuration text.

[English user and administrator guide](https://github.com/IANBLK/Zian-GTS/blob/main/docs/GUIDE.md) · [Guía en español](https://github.com/IANBLK/Zian-GTS/blob/main/docs/GUIA_ES.md)

List Pokémon from your party, browse offers, purchase Pokémon, withdraw listings and claim sale proceeds in a native interface.

Pokémon cards provide models and useful hover details. Filters, sorting, pagination and responsive layouts keep market and publishing controls aligned at GUI scales 3 and 4.

AVECOINS 2.3/2.4/2.5 wallets are supported. Trading is unavailable without a supported wallet rather than silently changing balances. LuckPerms is optional for permissions.

Journals, reservations and receipts protect concurrent purchases and retain interrupted-operation evidence. History maintenance preserves unresolved transactions and unclaimed proceeds.

Install on client and server with Minecraft 1.21.1, Java 21, NeoForge 21.1.x, Cobblemon 1.8.2 and Kotlin for Forge 5.10 or compatible newer 5.x. Open with /ZianGTS. Back up the world before upgrades or maintenance.

## Español

Publique Pokémon, consulte ofertas, compre, retire anuncios y reclame ganancias con AVECOINS 2.3/2.4/2.5. La interfaz adapta tarjetas y botones a ×3 y ×4. Los recibos conservan operaciones pendientes y ganancias sin reclamar.

## Latest update — 1.1.0

Market operations are now journaled (append-only with checksums and checkpoints) on SQLite storage, and the market fails closed into read-only mode if the journal is damaged. Pokémon bought back by their seller are reconciled by UUID on login. Added an in-game editor and hot reload for the market limits (`market.json`), automatic return of expired listings, bounded history pages and explicit permission requirements on every `/ZianGTS` command. AveCoins failures are now reported as failures. Layout fixes and fully translated texts. Review fixes included.

Requires **Zian Core** (`ziancore`) on client and server: it provides the SQLite driver, so the jar is much smaller. Built for NeoForge 21.1.268 with updated dependencies.

## Novedades — Español

El mercado guarda sus operaciones en un diario (solo añadir, con sumas de control y puntos de control) sobre SQLite y, si el diario se daña, pasa a solo lectura en vez de seguir. Los Pokémon recomprados por su vendedor se concilian por UUID al entrar. Nuevo editor en el juego y recarga en caliente de los límites del mercado (`market.json`), devolución automática de anuncios caducados, páginas de historial acotadas y permisos explícitos en todos los comandos de `/ZianGTS`. Los fallos de AveCoins se informan como fallo. Correcciones de interfaz y textos totalmente traducidos.

Requiere **Zian Core** (`ziancore`) en cliente y servidor: aporta el driver SQLite y el jar pesa mucho menos. Compilado para NeoForge 21.1.268 con dependencias actualizadas.

Minecraft 1.21.1 · NeoForge · Java 21. Install the same mod version on client and server. Back up your world before upgrading; replace the old JAR instead of keeping both copies.
