---
paths:
  - "src/main/resources/assets/fogged/textures/**"
  - "src/main/resources/assets/fogged/models/**"
  - "src/main/resources/assets/fogged/blockstates/**"
  - "blockbench/**"
---

# Art: match vanilla and Create

Plain blocks and items look vanilla; machines and anything kinetic look Create. Both keep 16 pixels per
block.

1. **16 pixels per block, everywhere.** Single-face block and item textures are 16×16. Entity and Blockbench models
   use the same pixel size, so one texture pixel covers 1/16 of a block on every model. No mixels: never
   scale a cube or its UVs so its pixels come out finer or coarser than its neighbours'.
2. **Sheet size follows the model.** Size any texture sheet to its UV layout at 16 px per block, never
   larger for detail. Complex machines may pack several faces into one sheet, as Create does.
3. **Palette by family.** Plain blocks use colours close to vanilla materials of the same kind (stone,
   iron, copper, wood). Machines use Create's families: a material set in a darker frame (andesite in wood,
   brass in dark brown, copper in dark grey), so the tier reads from the frame. Shade with hand-picked ramps,
   around 7 to 32 colours per 16×16 texture, no gradients, no noise filters, no photo sources, and almost no
   semi-transparent pixels.
   fogged's own materials (from the murk, fog biomes, underground structures, or the under-bedrock world
   and its creatures) each get one family that can't be mistaken for a vanilla or Create material. Record a
   family below the first time it is used, and reuse it for every block and item made from that material.
4. **Readable at a distance.** Silhouette and two or three main tones carry the block or mob. Fine detail
   that disappears beyond 8 blocks is cut.
5. **Particles are 8×8 or 16×16**, in the same pixel style, animated by frames rather than smooth scaling.
6. **Models use vanilla parents** (`block/cube_all`, `block/cube_column`, `item/generated`,
   `item/handheld`) when the shape allows. Custom models keep cubes on the 1/16 grid, except overlay plates
   nudged 0.05 to 0.1 pixel to stop z-fighting. Static block and item models rotate cubes only at the
   angles vanilla allows (0, ±22.5, ±45); animations on entities and machines are not restricted.

## fogged material families

None recorded yet. Each entry: material name, where it comes from, the vanilla tier it is level with,
its niche, its colour ramp (darkest to lightest hex), and its frame colour if machines use it.
