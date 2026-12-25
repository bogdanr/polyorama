# Art gallery

The *Galerie* scene shows your Immich photos, and it also hangs **art collections**: paintings and photographs from museums and from any image link, in a frame chosen for each collection, with a small museum label beside each work.

- **Collections are small files.** One `.polygallery.json` holds the collection's name, its look and its works: an image URL, the title, artist, year, a short description (EN/RO), the credit, a link to the work's page and, optionally, the real size in cm. No images are stored or shipped: every projector fetches the works itself.
- **Built in:** Famous Portraits, Historic Photographs, Architecture in Painting, Irving Penn, Impressionists, Japanese Prints, Dutch Golden Age, Romanian Painters, Helmut Newton (Big Nudes), Monumental Paintings, Night Terrors (Halloween), Architecture in Photographs, Post-Impressionists, Romantic Landscapes, Early Modern and Abstract, and The Universe from NASA and ESA. Each holds one medium (paintings, photographs or prints) and, where a museum record gives it, the work's real size. They are links only. Edit one and your version replaces it on every wall; *Reset* brings the original back.
- **The look of each collection:** frame (black satin, white lacquer, natural oak, dark walnut, carved gold leaf, baroque gilt (wide, carved, with corner and middle cartouches, for monumental paintings), Italian cassetta, Dutch ebony ripple, white and gold, brushed silver, a shadow box, a flat colour you pick, or none: the bare work, without a passepartout either), frame width, passepartout width (5 % steps up to 80 % of the work's short side, 10 % by default) and colour (six tones chosen for a projected wall), works per wall (1–4), how much of the wall's height they may take (up to the full projection), shuffled or in your order, how long each work stays, brightness, and the label on/off with its size. A single work can override the frame.
- **The label** is plain white text on the wall, no panel: the title in an italic serif (Cormorant Garamond), artist and year, the description and the credit in a geometric sans (Jost; both fonts are OFL and bundled). It sits beside the work, or under it when the column is narrow, and is only as large as it needs to be readable.
- **Hung like a museum.**
  - **Period frames:** with the frame set to *Period*, each work gets the frame of its time and school: an Italian *cassetta* before 1600, Dutch ebony ripple for 17th-century Dutch and Flemish painting, Baroque gilding for the 17th–18th century, carved gold for the 19th, white and gold for the Impressionists, thin black for photographs and natural wood for prints. Any work can override it.
  - **Passepartouts only for works on paper:** a collection says what its works are (paintings, photographs, prints, drawings). Paintings hang in their frame, which brings its own liner as real frames do (a gilt fillet on Baroque and Dutch frames, linen on 19th-century ones); photographs, prints and drawings get a passepartout, kept just below the work's white so it never outshines it on a projector.
  - **Labels in museum order:** ARTIST, *Title, date*, then the text.
  - **Room text:** a collection opens with its title and introduction on the main wall.
  - **Projector-aware tone:** a gentle exposure toward a common level (±0.5 EV) and lifted deep shadows, so dark Old Masters keep their detail above the projector's grey black (per collection: museum, as scanned, vivid).
  - **Museum height:** with the picture's width and its height above the floor measured on the Room page, works are centred at 145 cm, as in a museum.
- **Never cropped.** A work keeps its proportions: the frame is built around it.
- **Realistic frames.** Each frame is a real moulding profile (coves, beads, bevels, carving) lit by a picture light from above, with real wood (CC0 scans from ambientCG), gold leaf and brushed metal; it casts its shadow onto the passepartout and the work. One shader (`assets/web/gallery/frame.frag`) draws them on the walls and in the web editor's preview, so the preview is what the walls show. `http://<projector>:8400/gallery/frames.html` shows every frame side by side.
- **Real size.** Measure the width of each projector's picture and enter it on the Room page. With the gallery's `size` set to *Real size*, works with a known size hang at their real size, shrunk only when they don't fit.
- **Curating:** on the **Art** page, search The Met and Wikimedia Commons and add works with one click, paste an image address or a Met or Commons page, edit the label texts, reorder, and preview the look with the walls' fonts.
- **Offline and fast start.** Every projector keeps a small copy of each work it showed (~1600 px, ~300 KB; cluster setting `art_cache_mb`, 300 MB by default). It asks its peers first, so a cluster downloads each work once and the walls cover each other when the internet is down. *Keep offline* fetches a whole collection ahead of time. A link that has gone is skipped and reported as broken.
- **Sharing:** *Export* saves the collection file; *Import a file* or *Import from a link* adds one to every wall. Collections replicate across the cluster like mood packs.

```sh
GET  /api/art                          collections (slot, works, offline and broken counts) + cache
GET  /api/art/<id>                     the collection file (export)
POST /api/art/install[?url=]           save a collection (body or a shared link) on every wall
POST /api/art/<id>/delete | offline    remove everywhere | fetch every work now
GET  /api/art/search?source=met|commons&q=   open-access works, ready to add
POST /api/scene?id=gallery&collection=a1      show a collection (a1..a20 built in, a21..a32 yours)
```

From a checkout: `tools/poly art-check <file>` validates a collection and checks that every link still answers (no projector needed); `poly art-install`, `poly art-export` and `poly art-list` talk to the cluster.
