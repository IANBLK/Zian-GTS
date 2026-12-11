# Zian-GTS

Mercado de Pokémon (GTS) para Cobblemon, NeoForge 1.21.1, Kotlin. Mod id `ziangts`. Diario de transacciones durable con recuperación; integra AveCoins. Atribución MIT del proyecto original: conservarla.

## Reglas fijas (detalle en la skill `zian-mods`)

- Responde y escribe commits y PRs en español. Un hallazgo = un commit con su número; un lote = una rama (`fix/lote-x`) = un PR. Nunca se toca `main`.
- No reformatear líneas que no cambias. No subir jars. No subir dependencias fuera de ramas `chore/*`.
- No cambiar formatos de datos guardados sin migración. Los ids de registro son intocables.
- Todo subcomando admin lleva `.requires` explícito (en Youer olvidarlo lo abre a todos). Lo nuevo no depende de plugins: debe funcionar en NeoForge puro.
- Texto nuevo en `es_es`, `en_us` y `es_mx` con las mismas claves; el `es_es` existente no cambia salvo que Ian lo pida (el hook solo avisa).
- Toda función nueva trae su configuración editable dentro del juego (por ahora solo OP).
- No des nada por terminado sin compilar y probar; si no puedes, dilo.
- Pruebas completas con el banco (`D:\Claude\zian\banco`, skill `zian-banco`) antes de pedir prueba o fusión.

## Compilar y probar (Windows)

- `.\gradlew.bat build`. Para gastar menos tokens usa el resumen de la skill `zian-mods` (sección "Cómo gastar pocos tokens").

## Este repo

- Rama base: `main` (`dev/reconstruction` también está protegida). Comandos: raíces `ZianGTS` y `zianstorage`.
- Archivos clave: `TradeEngine.kt` (`purchase`, `withdraw`), `DurableTradeJournal.kt`, `DurableMarketStore.kt`, `V2MarketNetwork.kt`, `EconomyPort.kt`.
- "Shiny" no se traduce. Siempre se muestra el nombre real del jugador (nunca el apodo).
- Editor OP del mercado: `/gts admin editor` y `/gts admin editor deshacer` (nodo `ziangts.admin.editor`) y `/gts admin reload` (`ziangts.admin.reload`); validación en servidor (`MarketEditorChecks`), `market.json` con copia `.bak` y registro `[ZIAN-AUDIT]`. Plan: `docs/plan/gts-editor.md`.
