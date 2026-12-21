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

## Latest update — 1.1.1

`/zianstorage` is now unified across Zian mods: each mod checks its own permission (`ziangts.admin.storage`) and a player without permission no longer sees the command. LuckPerms wildcards (`*`) do not grant the admin permissions; without LuckPerms, OP level 3 is required. Updating all Zian mods at once is recommended (with mixed versions, an admin who only has the LuckPerms node may not get in). On Youer, the OP fallback of `/zianstorage` now consults the OP list (fixes a player without OP being able to use `/zianstorage gts status`).

## Novedades — Español

`/zianstorage` queda unificado entre los mods Zian: cada mod comprueba su propio permiso (`ziangts.admin.storage`) y un jugador sin permiso ya no ve el comando. Los comodines de LuckPerms (`*`) no conceden los permisos de administración; sin LuckPerms hace falta OP 3. Se recomienda actualizar todos los mods Zian a la vez (con versiones mezcladas, un admin con solo el nodo de LuckPerms puede no entrar). En Youer, el respaldo de OP de `/zianstorage` ahora consulta la lista de OPs (corrige que un jugador sin OP pudiera usar `/zianstorage gts status`).

Minecraft 1.21.1 · NeoForge · Java 21. Install the same mod version on client and server. Back up your world before upgrading; replace the old JAR instead of keeping both copies.
