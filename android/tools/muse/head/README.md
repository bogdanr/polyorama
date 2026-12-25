# The realistic Muse head: design variants

Draws one 3D head wearing the band in five line looks (A Ink, B Slices, C Engraving, D Topology, E Ink and light).
The owner chose A (Ink): `export.py` packs it for the app (`MuseHead.kt`), the rest stays as the study it was chosen from.

    python -I model.py <makehuman checkout> <work>/head     # base mesh + targets -> head.raw.npz
    python -I export.py <work> ../../../core/src/main/resources/muse/head.bin
    python -I render.py <work> <out> [ABCDE] [--film]       # stills, contact sheet, films (VAAPI H.264)

Needs numpy, scipy, matplotlib, Pillow, a C compiler (`raster.c`) and ffmpeg.

**Source mesh:** MakeHuman base mesh and targets, https://github.com/makehumancommunity/makehuman, commit
`a8bc2d54ff0ac92e78ff71431b1023eda42bf482`, CC0 1.0 (LICENSE.md section C, LICENSE.ASSETS.md). The face is the mean of
six targets, not a person. No MakeHuman code (AGPL) is used.
