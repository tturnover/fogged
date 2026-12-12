---
paths:
  - "src/main/java/com/fogged/FogModifier.java"
  - "src/main/java/com/fogged/FogPlaneRenderer.java"
  - "src/main/java/com/fogged/FogVapor.java"
  - "src/main/java/com/fogged/FogShaders.java"
  - "src/main/java/com/fogged/MurkComposite.java"
  - "src/main/java/com/fogged/MurkMotes.java"
  - "src/main/java/com/fogged/SceneDepth.java"
  - "src/main/java/com/fogged/DhFarPass.java"
  - "src/main/java/com/fogged/DistantHorizonsCompatibility.java"
  - "src/main/java/com/fogged/IrisCompatibility.java"
  - "src/main/java/com/fogged/IrisShaderPatcher.java"
  - "src/main/java/com/fogged/mixin/LevelRendererMixin.java"
  - "src/main/java/com/fogged/mixin/compat/{SodiumChunkLayerMixin,IrisPipelineMixin}.java"
  - "src/main/resources/assets/fogged/shaders/**"
---

# Rendering: one owner, one stage map

The murk is drawn by several passes (`FogModifier`, `FogPlaneRenderer`, `FogVapor`, `MurkComposite`,
`DhFarPass`, `MurkMotes`). Where they each compute fog their own way, they overlap and fight vanilla's
render layers. Power of Ten rule 6 and Stupid and Dumb rule 4 apply here first:

- Murk density comes from one place: one GLSL include and one Java helper. Every pass calls it; no pass
  computes its own fade.
- Each pass documents, at its event handler, the stage it draws at, the depth it reads and writes, and
  what changes under Iris, Sodium and Distant Horizons.
- A new pass, or a pass moved to another stage, updates that documentation in the same change.
