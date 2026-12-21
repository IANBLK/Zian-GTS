# Zian GTS

A safe Pokémon market (GTS) for Cobblemon servers. / Mercado de Pokémon (GTS) seguro para servidores Cobblemon.

## 📖 Guide / Guía

**Full guide with installation, commands, permissions and configuration:** [English](https://ianblk.github.io/Zian-Docs/en/gts/) · [Español](https://ianblk.github.io/Zian-Docs/gts/)

All Zian mods: [ianblk.github.io/Zian-Docs/en](https://ianblk.github.io/Zian-Docs/en/) · [ianblk.github.io/Zian-Docs](https://ianblk.github.io/Zian-Docs/)

## What it does

- Players **list Pokémon from their party**, browse offers, **buy with a confirmation step**, withdraw their own listings and **collect their sales**, all from a native interface (`/ZianGTS` or `/gts`).
- Pokémon cards show the model and details on hover. Filters, sorting and pages keep the screens tidy at GUI scales 3 and 4.
- Payments use **AVECOINS** coins and tickets. Without a supported wallet the market stays closed instead of touching balances.
- Every purchase goes through an **operations journal**: if the server crashes mid-operation, the market locks and an administrator reviews it before reopening. Unresolved operations and unclaimed sales are never lost.
- Market limits (offers per player, expiry, prices) are changed **in game**. Optional SQLite storage through Zian Core.
- Permissions work with **LuckPerms** (optional) and on **Youer** servers.

## Requirements

Install on **client and server**:

| | Version |
|---|---|
| Minecraft | 1.21.1 |
| NeoForge | 21.1.268 (21.1.228 or newer) |
| Java | 21 |
| Cobblemon | 1.8.4 (1.8.x) |
| Kotlin for Forge | 5.13 (5.10 or newer 5.x) |
| **Zian Core** | 1.0.0 or newer (required) |
| AVECOINS | 3.0 (needed in practice: without it the market does not open) |
| LuckPerms | optional, server only |

**Language notice:** most in-game texts are written in Spanish first; English translations exist, but texts written by the administrator are never translated. The web guide explains every screen in both languages.

## Español

- Los jugadores **publican Pokémon de su equipo**, consultan ofertas, **compran con confirmación**, retiran sus anuncios y **cobran sus ventas** desde una interfaz nativa (`/ZianGTS` o `/gts`).
- Pagos con monedas y tickets de **AVECOINS**. Sin un monedero compatible el mercado no abre, en vez de tocar saldos.
- Cada compra pasa por un **diario de operaciones**: si el servidor se cae a mitad, el mercado se bloquea hasta que un administrador lo revisa. No se pierden operaciones ni ganancias sin cobrar.
- Los límites del mercado se cambian **en el juego**. Almacenamiento SQLite opcional con Zian Core. Permisos con **LuckPerms** (opcional) y en servidores **Youer**.
- Requisitos: Minecraft 1.21.1, NeoForge 21.1.268, Java 21, Cobblemon 1.8.4, Kotlin for Forge 5.13, **Zian Core** y AVECOINS 3.0, en cliente y servidor.
- **Guía completa:** [ianblk.github.io/Zian-Docs/gts](https://ianblk.github.io/Zian-Docs/gts/)

## Latest update — 1.1.1

`/zianstorage` is now unified across Zian mods: each mod checks its own permission (`ziangts.admin.storage`) and a player without permission no longer sees the command. LuckPerms wildcards (`*`) do not grant the admin permissions; without LuckPerms, OP level 3 is required. Updating all Zian mods at once is recommended (with mixed versions, an admin who only has the LuckPerms node may not get in). On Youer, the OP fallback of `/zianstorage` now consults the OP list (fixes a player without OP being able to use `/zianstorage gts status`).

## Novedades — Español

`/zianstorage` queda unificado entre los mods Zian: cada mod comprueba su propio permiso (`ziangts.admin.storage`) y un jugador sin permiso ya no ve el comando. Los comodines de LuckPerms (`*`) no conceden los permisos de administración; sin LuckPerms hace falta OP 3. Se recomienda actualizar todos los mods Zian a la vez (con versiones mezcladas, un admin con solo el nodo de LuckPerms puede no entrar). En Youer, el respaldo de OP de `/zianstorage` ahora consulta la lista de OPs (corrige que un jugador sin OP pudiera usar `/zianstorage gts status`).

Minecraft 1.21.1 · NeoForge · Java 21. Install the same mod version on client and server. Back up your world before upgrading; replace the old JAR instead of keeping both copies.
