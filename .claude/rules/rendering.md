---
paths:
  - "src/main/java/com/fogged/render/**"
  - "src/main/java/com/fogged/compat/{DhFarPass,DistantHorizonsCompatibility,IrisCompatibility,IrisShaderPatcher}.java"
  - "src/main/java/com/fogged/mixin/LevelRendererMixin.java"
  - "src/main/java/com/fogged/mixin/compat/{SodiumChunkLayerMixin,IrisPipelineMixin}.java"
  - "src/main/resources/assets/fogged/shaders/**"
---

# Rendering: one owner, one stage map

The murk is drawn by several passes (`FogModifier`, `FogPlaneRenderer`, `FogVapor`, `MurkComposite`,
`DhFarPass`, `MurkMotes`). Where they each compute fog their own way, they overlap and fight vanilla's
render layers. Power of Ten rule 6 and Stupid and Dumb rule 4 apply here first:

- Murk density comes from one place: `fogged_murkfog.glsl` draws the curves (linear fog, murk fog, rim
  fade) and `MurkFog.java` gives the distances (fog start and end, surface fog, rim, visible reach). Every
  pass calls them; no pass computes its own fade.
- Each pass documents, at its event handler, the stage it draws at, the depth it reads and writes, and
  what changes under Iris, Sodium and Distant Horizons.
- A new pass, or a pass moved to another stage, updates that documentation in the same change.
