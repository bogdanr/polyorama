# Polyorama changelog
The main things each update brings, newest first. One section per date (UTC, the date in the
version name: `2026.11.06-g69f521ff`). Every user-visible change gets one short line in English
and in Romanian:

    - en: What changed, in a few words
      ro: Ce s-a schimbat, în câteva cuvinte

`tools/release/publish_update.py` puts the lines newer than the channel's previous release into
the update (the wall shows them when it asks, the web UI under System); the GitHub release uses
the same text. Fixes nobody would notice don't need a line.

## 2026-12-03
- en: Panoramic video: changing the sound, or a clip's own sound, takes effect at once instead of at the next clip, and an update of the video library no longer silences it. The clip editor says when the scene's sound is on but the clip's is off
  ro: Video panoramic: schimbarea sunetului, sau a sunetului unui clip, se aude imediat, nu abia la clipul următor, iar o actualizare a bibliotecii video nu-l mai oprește. Editorul de clipuri spune când sunetul scenei e pornit, dar al clipului e oprit
- en: Connections (web): a connected speaker, headphones or MIDI keyboard has its test on its row again, and the notes and knobs a keyboard sends show next to its state
  ro: Conexiuni (web): un difuzor, niște căști sau o claviatură MIDI conectate au din nou testul pe rândul lor, iar notele și butoanele trimise de claviatură apar lângă stare
- en: Connections: one place for what the room is connected to (web: Settings, Connections; phone: Settings, Connections; wall: Settings, Connections). Bluetooth devices are one list for all projectors, each with the projector it is on; a tap moves a speaker to another projector, renames or forgets it. Photos (Immich), Cameras (Frigate) and Voice (fono) always say whether they are connected, and on which projector not. Bluetooth is no longer under Room, Devices or Projectors; the time zone is under System
  ro: Conexiuni: un singur loc pentru tot la ce e conectată camera (web: Setări, Conexiuni; telefon: Setări, Conexiuni; perete: Setări, Conexiuni). Dispozitivele Bluetooth sunt o singură listă pentru toate proiectoarele, fiecare cu proiectorul pe care este; o atingere mută o boxă pe alt proiector, o redenumește sau o uită. Fotografii (Immich), Camere (Frigate) și Voce (fono) spun mereu dacă sunt conectate și pe ce proiector nu. Bluetooth nu mai e la Cameră, Dispozitive sau la Proiectoare; fusul orar e la Sistem
- en: Apps: one page to open and manage apps (web: Library, Apps; phone: Library, Apps). The projector is chosen in the top bar, one click opens an app, and each app is either on every projector or only on one. "Add app" suggests Plex and YouTube and offers what any projector has; an app for every projector installs by itself. The wall's Apps row shows the same list.
  ro: Aplicații: o singură pagină de unde deschizi și aranjezi aplicațiile (web: Bibliotecă, Aplicații; telefon: Bibliotecă, Aplicații). Proiectorul se alege în bara de sus, un clic deschide aplicația, iar fiecare aplicație e fie pe toate proiectoarele, fie doar pe unul. „Adaugă aplicație” sugerează Plex și YouTube și arată ce are orice proiector; o aplicație pentru toate proiectoarele se instalează singură. Rândul Aplicații de pe perete arată aceeași listă.
- en: Prism: the swarm keeps its depth all the time. Three forms in turn, each a red layer in the room crossing a blue one behind the walls: the double helix, six spinning globes with a red front and a blue back, and red waves rolling one way round the room over blue ones rolling the other way. The tide and the two flocks of scattered beads are gone. The ceiling and the floor show a whirlpool of red arms turning over blue ones
  ro: Prismă: roiul își păstrează adâncimea tot timpul. Trei forme pe rând, fiecare un strat roșu în cameră care se încrucișează cu unul albastru din spatele pereților: spirala dublă, șase globuri care se învârt, cu fața roșie și spatele albastru, și valuri roșii care se rostogolesc într-un sens în jurul camerei peste valuri albastre care merg în celălalt sens. Mareea și cele două stoluri de mărgele împrăștiate au dispărut. Tavanul și podeaua arată un vârtej cu brațe roșii care se rotesc peste brațe albastre
- en: Prism: four flights in solid layers of depth, red in the room and blue far behind the walls: Depth layers (bands of hills), Canyon flight (its walls rising past you, stone arches overhead), City at night (blocks of every height with lit windows) and Coral reef (coral heads, fish swimming in front of them). The colours of depth are spaced as the glasses show them
  ro: Prismă: patru zboruri în straturi pline de adâncime, roșu în cameră și albastru departe în spatele pereților: Straturi de adâncime (benzi de dealuri), Zbor prin canion (pereții lui trec pe lângă tine, arcade de piatră deasupra), Oraș noaptea (blocuri de toate înălțimile, cu ferestre luminate) și Recif de corali (corali, pești care înoată prin fața lor). Culorile adâncimii sunt așezate cum le arată ochelarii

## 2026-12-01
- en: Prism: one swarm of beads for the whole room, for ChromaDepth glasses. It flies from wall to wall, over the ceiling and the floor, into the room (red) and out behind the walls (blue), as a tide, two flocks and a double helix in turn. The shapes that stay on one wall are still there
  ro: Prismă: un singur roi de mărgele pentru toată camera, pentru ochelari ChromaDepth. Zboară de pe un perete pe altul, peste tavan și podea, vine în cameră (roșu) și iese în spatele pereților (albastru), pe rând ca o maree, două stoluri și o spirală dublă. Formele care stau pe un singur perete au rămas
- en: Time machine: the tunnel is drawn for ChromaDepth glasses as they measured: five pure colours from red (near) to blue (far), fewer and shorter strands on black, no more light than the Red, Green and Blue light of Settings, Room; the years counter is pure red
  ro: Mașina timpului: tunelul e desenat pentru ochelarii ChromaDepth așa cum i-am măsurat: cinci culori pure de la roșu (aproape) la albastru (departe), fire mai puține și mai scurte pe negru, nu mai multă lumină decât Lumina roșie, verde și albastră din Setări, Cameră; contorul anilor e roșu pur
- en: Time machine: a new place, the laboratory where the machine is built. The ride now starts there, and the machine winds up before each launch. Five workbenches show real science of time, each moving by its real law, in a guided tour of three short steps per bench told on the bench's own wall: pendulums and gears (a metre swings in two seconds, a quarter of it in one), a generator (the faster the magnet, the brighter the bulb), an atomic clock and two light clocks (the moving one ticks slower, as Einstein showed), a tree's rings and carbon-14 (half goes out every 5,730 years), a gyroscope. The new Mechanism setting keeps the tour at one bench
  ro: Mașina timpului: un loc nou, laboratorul în care se construiește mașina. Călătoria pornește acum de acolo, iar mașina se încarcă înaintea fiecărei lansări. Cinci bancuri de lucru arată știința adevărată a timpului, fiecare mișcându-se după legea lui reală, într-un tur ghidat cu trei pași scurți la fiecare banc, povestiți pe peretele bancului: pendule și roți dințate (un metru bate în două secunde, un sfert în una), un generator (cu cât magnetul e mai iute, cu atât becul e mai luminos), un ceas atomic și două ceasuri de lumină (cel care se mișcă ticăie mai rar, cum a arătat Einstein), inelele unui copac și carbonul 14 (jumătate se stinge la fiecare 5 730 de ani), un giroscop. Setarea nouă Mecanism ține turul la un singur banc
- en: Time machine: the worlds are alive and repainted. Trees have boughs and leaves lit by the moon, mountains have lit and shaded faces. People and animals are redrawn and walk with their feet planted; the storyteller tells his tale with both hands. Fires light what is round them and flicker, sparks rise, fireflies drift, snow falls in the ice age, grass moves in the wind, the lakes ripple. Bucharest of 1930 has people out walking, a horse cab and a big wheel that turns; today's Bucharest has walkers, a cyclist and a drone show; the future is a garden city with a forest under a glass dome. The Stone Age, 1930 and the laboratory have their own ceiling and floor
  ro: Mașina timpului: lumile sunt vii și repictate. Copacii au crengi și frunze luminate de lună, munții au fețe luminate și umbrite. Oamenii și animalele sunt redesenați și pășesc cu tălpile pe pământ; povestitorul își spune povestea cu amândouă mâinile. Focurile luminează ce e în jur și pâlpâie, scânteile urcă, licuricii plutesc, în epoca de gheață ninge, iarba se mișcă în vânt, lacurile se încrețesc. Bucureștiul din 1930 are oameni la plimbare, o trăsură și o roată mare care se învârte; Bucureștiul de azi are trecători, un biciclist și un spectacol de drone; viitorul e un oraș-grădină cu o pădure sub un dom de sticlă. Epoca de piatră, 1930 și laboratorul au tavanul și podeaua lor

## 2026-11-28
- en: Every projector on a wall has its own colour (eight, chosen to stay apart even on a dim projector); ceiling and floor projectors are white. Text is bright white
  ro: Fiecare proiector de pe perete are culoarea lui (opt, alese să se distingă și pe un proiector slab); proiectoarele de pe tavan și podea sunt albe. Textul e alb strălucitor
- en: Time machine: a new age, the Stone Age ten thousand years ago: a camp by a lake where an elder tells a story at the fire, children listen, a flint knapper works and a tame wolf rests; a rock painted with horses, aurochs and hands, painted by torchlight; the fishermen's village of Lepenski Vir by the Iron Gates; the stone circle of Göbekli Tepe; aurochs on the shore, hunters coming home with their wolves, dugouts fishing by torchlight; fifteen things to learn and its own sounds (the fire crackling, an owl, a drum, a bone flute)
  ro: Mașina timpului: o epocă nouă, epoca de piatră, acum zece mii de ani: o tabără lângă un lac unde un bătrân spune o poveste la foc, copiii ascultă, un meșter cioplește cremene și un lup îmblânzit se odihnește; o stâncă pictată cu cai, bouri și mâini, la lumina torței; satul pescarilor de la Lepenski Vir, lângă Porțile de Fier; cercul de piatră de la Göbekli Tepe; bouri pe mal, vânători care se întorc cu lupii lor, pirogi la pescuit cu torțe; cincisprezece lucruri de învățat și sunetele ei (focul care trosnește, o bufniță, o tobă, un fluier de os)
- en: Settings, Room, 3D glasses (web): while a calibration runs, its pages are buttons right under it, with Stop
  ro: Setări, Cameră, ochelari 3D (web): cât rulează o calibrare, paginile ei sunt butoane chiar sub ea, cu Stop
- en: Time machine: every world is now at night, light on a black wall: a floodlit castle above a village of lit windows, the northern lights over the ice age, the moon on the pyramids, the volcano's fire, a town of lamps and a big wheel, a future city of light. Lakes mirror the lights in calm streaks.
  ro: Mașina timpului: toate lumile sunt acum noaptea, lumină pe un perete negru: un castel luminat deasupra unui sat cu ferestre aprinse, aurora boreală peste epoca de gheață, luna pe piramide, focul vulcanului, un oraș cu felinare și o roată mare, un oraș al viitorului făcut din lumini. Lacurile oglindesc luminile în dâre liniștite.
- en: ChromaDepth glasses calibration measures the pair's limits: which colour pairs have depth, the brightness and edge softness at which its copies go, the shift of each lens from -10 to 10 mm in 1 mm steps; no words on the wall
  ro: Calibrarea ochelarilor ChromaDepth măsoară limitele perechii: ce perechi de culori au adâncime, la ce luminozitate și moliciune a marginilor dispar copiile, deplasarea fiecărei lentile de la -10 la 10 mm, din 1 în 1; fără text pe perete
- en: ChromaDepth glasses: Red, Green and Blue light (%) in Settings › Room › ChromaDepth glasses, the most of each colour scenes give the pair before its copies show, set live on the calibration's Light of each colour page
  ro: Ochelari ChromaDepth: Lumină roșie, verde și albastră (%) în Setări › Cameră › Ochelari ChromaDepth, cât de mult din fiecare culoare dau scenele înainte să apară copiile, reglate pe viu pe pagina Lumina fiecărei culori din calibrare
- en: Prism, for ChromaDepth glasses: a globe, a double helix, a ring, a galaxy and a wave made of beads turning in space, each bead blue far away through cyan, green and yellow to red close up; every wall shows another shape and between shapes the beads fly out of the wall towards the room
  ro: Prismă, pentru ochelari ChromaDepth: un glob, o spirală dublă, un inel, o galaxie și un val din mărgele care se rotesc în spațiu, fiecare mărgea albastră departe, apoi cyan, verde, galbenă și roșie aproape; fiecare perete arată altă formă, iar între forme mărgelele zboară din perete spre cameră
- en: Time machine: a new age, between the wars: Bucharest in 1930 with trams, the Telephone Palace, the Arch of Triumph and the Athenaeum. Home is now Bucharest in 2026: blocks of flats and glass towers full of lit windows, Sky Tower, the floodlit Palace of the Parliament, cars along the river. Fireworks over the castle now and then; a glacier of ice towers under the northern lights.
  ro: Mașina timpului: o epocă nouă, perioada interbelică: Bucureștiul din 1930, cu tramvaie, Palatul Telefoanelor, Arcul de Triumf și Ateneul. Acasă e acum Bucureștiul din 2026: blocuri și turnuri de sticlă pline de ferestre aprinse, Sky Tower, Palatul Parlamentului luminat, mașini de-a lungul râului. Din când în când, artificii deasupra castelului; un ghețar de turnuri de gheață sub aurora boreală.
- en: An applied Auto align turns off the projector's own auto keystone, which used to keep the result off the picture
  ro: O aliniere automată aplicată oprește auto keystone-ul propriu al proiectorului, care înainte împiedica rezultatul să ajungă pe imagine
- en: Auto align on a wall takes about a second and shows no pattern: the tilt sensor makes the picture's left and right edges vertical, even across a corner or several surfaces
  ro: Alinierea automată pe perete durează cam o secundă și nu mai arată niciun model: senzorul de înclinare face verticale marginile din stânga și dreapta, chiar și peste un colț sau mai multe suprafețe
- en: A failed Auto align says why beside the button
  ro: O aliniere automată eșuată spune de ce, lângă buton
- en: Picture corners (web and phone): small arrows beside each corner move it a pixel or two at a time, hold to keep moving
  ro: Colțurile imaginii (web și telefon): săgeți mici lângă fiecare colț îl mută cu un pixel sau doi, ține apăsat ca să continue
- en: Settings, Room: red-blue and ChromaDepth glasses each have their own section, explained, calibration first; changing a ChromaDepth value shows on the walls at once
  ro: Setări, Cameră: ochelarii roșu-albaștri și ChromaDepth au fiecare secțiunea lor, explicată, cu calibrarea primă; o valoare ChromaDepth schimbată se vede imediat pe pereți

## 2026-11-27
- en: 3D glasses in Settings, Room: calibrate red-blue glasses and ChromaDepth glasses there, on every wall at once. What a calibration finds is the room's, so every 3D scene draws for that pair; Anaglyph has no glasses options of its own any more, and out of the box it is set for a standard pair (red on the left eye, cyan on the right)
  ro: Ochelari 3D în Setări, Cameră: acolo se calibrează ochelarii roșu-albaștri și ochelarii ChromaDepth, pe toți pereții deodată. Ce găsește calibrarea rămâne al camerei, așa că fiecare scenă 3D desenează pentru perechea aceea; Anaglyph nu mai are opțiuni proprii pentru ochelari și pornește setat pentru o pereche obișnuită (roșu la ochiul stâng, cyan la dreptul)
- en: Time machine: a new game in Play, no camera needed. The room flies through time (countdown, tunnel, years rolling by, a narrator) to six worlds: the dinosaurs, the ice age, ancient Egypt, the Middle Ages, home and the future. A projector aimed at the ceiling or the floor joins in: the tunnel goes on overhead and underfoot, and every world has its sky above and its ground below. Every world has its own sounds and its own sights on each wall, and teaches: a dozen true things each, one about every minute, shown on the wall ahead and read by the narrator. The long journey is minutes long: one year a second at first, ever faster, with what it passes on the way. Words (where to, the countdown, the years) are on one picture per wall only. The worlds are painted in colour and light now: dinosaurs that look like the real animals (T. rex, Brachiosaurus, Triceratops, Pteranodon), mammoths in their hair, donkeys, knights and boats, mountains lit by the sun, snow on the spruces
  ro: Mașina timpului: un joc nou la Joacă, fără cameră. Camera zboară prin timp (numărătoare, tunel, anii care trec, un povestitor) spre șase lumi: dinozaurii, epoca de gheață, Egiptul antic, Evul Mediu, acasă și viitorul. Un proiector îndreptat spre tavan sau podea participă și el: tunelul continuă deasupra și dedesubt, iar fiecare lume are cerul ei sus și solul ei jos. Fiecare lume are sunetele ei și alte priveliști pe fiecare perete, și te învață ceva: câte douăsprezece lucruri adevărate, cam unul pe minut, pe peretele din față și spuse de povestitor. Drumul lung durează minute: la început un an pe secundă, apoi tot mai repede, cu ce întâlnește pe drum. Textele (destinația, numărătoarea, anii) apar doar pe câte un proiector pe fiecare perete. Lumile sunt pictate acum în culori și lumină: dinozauri care arată ca animalele adevărate (T. rex, brahiozaur, triceratops, pteranodon), mamuți cu blană, măgari, cavaleri și bărci, munți luminați de soare, zăpadă pe brazi
- en: Kinect gestures: to take control, raise a hand and stand still for a second, so someone walking past and waving no longer takes the wall. While Învățăm or the instrument is open, its movements no longer also change the scene.
  ro: Gesturi Kinect: ca să preiei controlul, ridică o mână și stai nemișcat o secundă, ca cineva care trece și face cu mâna să nu mai preia peretele. Cât timp Învățăm sau instrumentul este deschis, mișcările lui nu mai schimbă și scena.
- en: The entity: the wall behind it is now fully black, so the menu or the scene it was called from no longer shows through.
  ro: Entitatea: peretele din spatele ei este acum complet negru, deci meniul sau scena din care a fost chemată nu se mai vede prin ea.
- en: Gallery: a new projector opens on one of the built-in exhibitions, not on a message that the photo server is not set up. The exhibitions come first in the Collection list, and the photo server's collections last.
  ro: Galerie: un proiector nou se deschide cu una dintre expozițiile incluse, nu cu un mesaj că serverul de fotografii nu e configurat. Expozițiile sunt primele în lista Colecție, iar colecțiile de pe serverul de fotografii ultimele.

## 2026-11-25
- en: The web page now has a name: open http://polyorama.local/ from a phone or computer on the same network, with no address to remember. Any projector that is on answers, and polyorama-2.local reaches projector 2. A rooted projector also opens without the port (http://<projector>/); where no projector is rooted, use http://polyorama.local:8400/. The phone app and Home Assistant work as before.
  ro: Pagina web are acum un nume: deschide http://polyorama.local/ de pe un telefon sau calculator din aceeași rețea, fără să ții minte o adresă. Răspunde orice proiector pornit, iar polyorama-2.local ajunge la proiectorul 2. Un proiector cu root se deschide și fără port (http://<proiector>/); unde niciun proiector nu are root, folosește http://polyorama.local:8400/. Aplicația de telefon și Home Assistant merg ca înainte.

## 2026-11-18
- en: HY300 projectors: keystone changes now show at once, with no black screen and no restart (they used to restart the display for about 20 seconds, which sometimes switched the projector off). With Auto keystone on, a projector that is moved squares its picture again by itself within a few seconds, setting an older hand alignment aside
  ro: Proiectoarele HY300: corecția trapezoidală se aplică acum imediat, fără ecran negru și fără repornire (înainte reporneau afișajul timp de aproape 20 de secunde, iar uneori proiectorul se oprea). Cu Keystone automat pornit, un proiector mutat își îndreaptă singur imaginea în câteva secunde și lasă deoparte o aliniere manuală mai veche
- en: HY300 Pro+ projectors: the lamp now switches off and on in a fraction of a second like on the other walls. Its firmware used to power the whole projector off 20 seconds after the lamp went dark.
  ro: Proiectoarele HY300 Pro+: lampa se stinge și se aprinde acum într-o fracțiune de secundă, ca pe celelalte proiectoare. Firmware-ul lor oprea complet proiectorul la 20 de secunde după stingerea lămpii.
- en: Security: on HY300 Pro+ projectors two more factory services that report to the vendor (a usage uploader and an ad pop-up service that could install apps) are switched off, and their servers are blocked on every rooted wall.
  ro: Securitate: pe proiectoarele HY300 Pro+ sunt oprite încă două servicii din fabrică ce raportează producătorului (unul de statistici și unul de reclame, care putea instala aplicații), iar serverele lor sunt blocate pe toate proiectoarele cu root.

## 2026-11-17
- en: Video: a clip is now edited once for the whole room. Edit on a clip in "Clips in this room" opens a new editor with a real player: drag the two handles on the filmstrip to set where the clip starts and ends and the picture follows your finger; crop on the picture; looks, loop and sound beside it. Changes show at once and are saved for every projector. Each projector keeps only where the clip sits on its wall (Manage › Position)
  ro: Video: un clip se editează acum o singură dată pentru toată camera. „Editează” pe un clip din „Clipuri în această cameră” deschide un editor nou cu un player adevărat: trage cele două mânere de pe banda de cadre ca să alegi unde începe și unde se termină clipul, iar imaginea îți urmează degetul; decupezi direct pe imagine; aspectul, bucla și sunetul sunt alături. Schimbările se văd imediat și se salvează pentru toate proiectoarele. Fiecare proiector păstrează doar locul clipului pe peretele lui (Administrează › Poziție)

- en: Video: "Keep only this part" in the clip editor cuts the clip's file down to the part between Start and End on every projector, to free space (10 seconds of a 10 minute clip keeps a few MB); crop and look can still be changed afterwards. A bin next to Edit deletes a clip from the whole room
  ro: Video: „Păstrează doar această parte” din editorul de clipuri taie fișierul clipului la partea dintre Început și Sfârșit pe toate proiectoarele, ca să elibereze spațiu (10 secunde dintr-un clip de 10 minute ocupă câțiva MB); decuparea și aspectul se pot schimba și după. Un coș lângă Editează șterge un clip din toată camera
- en: Video: a looping clip now fades to black before its end and up again at its start (the frozen last frame is gone); a trimmed clip goes back to its start at once instead of holding its last frame
  ro: Video: un clip în buclă se stinge acum în negru înainte de sfârșit și revine la început (ultimul cadru înghețat a dispărut); un clip tăiat se întoarce imediat la început în loc să rămână pe ultimul cadru

## 2026-11-16
- en: New: Anaglyph (Discover). Shapes drawn in lines that turn half in front of the wall and half behind it, for red-blue 3D glasses: a four-dimensional cube, a gyroscope, a knot, a Möbius band and more. Every wall shows another shape and they change one wall at a time. The scene's settings say which eye has the red lens and how bright each colour is
  ro: Nou: Anaglif (Descoperă). Forme desenate din linii care se rotesc jumătate în fața peretelui și jumătate în spatele lui, pentru ochelari 3D roșu-albaștri: un cub cu patru dimensiuni, un giroscop, un nod, o bandă Möbius și altele. Fiecare perete arată altă formă și se schimbă pe rând, câte un perete. Setările scenei spun la ce ochi e lentila roșie și cât de puternică e fiecare culoare
- en: The room's volume now shows on one wall only, the main one (where the menu opens), instead of on every wall at once
  ro: Volumul camerei apare acum pe un singur perete, cel principal (unde se deschide meniul), în loc de toți pereții deodată
- en: Fixed: VMS-1 played from the phone stayed silent, and nothing done on the phone reached the walls, when the projector the phone is paired with had its lamp off
  ro: Reparat: VMS-1 cântat de pe telefon rămânea mut și nimic din ce făceai pe telefon nu ajungea pe pereți, când proiectorul cu care e asociat telefonul avea lampa stinsă
- en: A projector whose fan stops with its lamp no longer turns the lamp back on by itself a few minutes after going dark: it slows its processor while dark, and relights to cool only from 90 °C (rooted projectors slow down; the limit is for all). The heat alarm's critical level is 90 °C unless you set your own
  ro: Un proiector al cărui ventilator se oprește odată cu lampa nu își mai reaprinde singur lampa la câteva minute după ce s-a stins: își încetinește procesorul cât e stins și reaprinde pentru răcire doar de la 90 °C (proiectoarele cu root încetinesc; limita e pentru toate). Nivelul critic al alarmei de căldură este 90 °C dacă nu l-ai setat tu
- en: New: Colour test. Every wall of the room shows plain white, red, green, blue or black, to check a projector's picture (Settings › Projectors › Colour test on the wall, Left / Right change the colour on every wall; or Room › Checks › Check colours in the web page, for one projector or all)
  ro: Nou: Test de culoare. Fiecare perete din cameră arată alb, roșu, verde, albastru sau negru simplu, ca să verifici imaginea unui proiector (Setări › Proiectoare › Test de culoare pe perete, Stânga / Dreapta schimbă culoarea pe toți pereții; sau Cameră › Verificări › Verifică culorile în pagina web, pentru un proiector sau toate)
- en: New: Colour match. Each projector has Red, Green and Blue levels (Room › Checks › Check colours, or its Picture settings), so every wall can show the same white; rooted projectors only
  ro: Nou: Potrivirea culorilor. Fiecare proiector are niveluri de Roșu, Verde și Albastru (Cameră › Verificări › Verifică culorile, sau setările lui de Imagine), ca toți pereții să arate același alb; doar pe proiectoarele cu root
- en: HY350 projectors (the model without a camera) now have the Focus − / + buttons in Room setup; they also reach past the lens's factory limit
  ro: Proiectoarele HY350 (modelul fără cameră) au acum butoanele Focalizare − / + în Configurarea camerei; trec și de limita din fabrică a lentilei
- en: Fixed: the physical room plan started over (back in its 2D view) whenever another projector was picked, in the plan or on the top bar; it now also reopens in the view used last
  ro: Reparat: planul fizic al camerei o lua de la capăt (înapoi în vederea 2D) ori de câte ori era ales alt proiector, în plan sau în bara de sus; acum se și redeschide în ultima vedere folosită
- en: Room setup stops asking: a picture-adjustment session left open closes by itself after 30 minutes (kept as it is), the plan no longer asks "keep mine / take theirs" or what to do when Picture arrangement changed, and a projector whose place is still a guess simply follows
  ro: Configurarea camerei nu mai întreabă: o sesiune de ajustare a imaginii lăsată deschisă se închide singură după 30 de minute (păstrată așa cum e), planul nu mai întreabă „ale mele / ale lor” și nici ce să facă atunci când s-a schimbat aranjarea imaginilor, iar un proiector al cărui loc e încă o estimare o urmează pur și simplu
- en: Fixed: a page from a projector sometimes opened as the error text "Read timed out" until reloaded
  ro: Reparat: o pagină de pe un proiector se deschidea uneori ca textul de eroare „Read timed out” până la reîncărcare
- en: Rooted projectors switch the maker's app store, updaters and other bloat off by themselves at every start, close the factory backdoors, and never show superuser notices
  ro: Proiectoarele cu root opresc singure, la fiecare pornire, magazinul de aplicații, actualizările și alte aplicații inutile ale producătorului, închid ușile din spate din fabrică și nu mai arată notificări de superuser
- en: Video library: every clip in the room is listed once, with a switch per projector. Tap a projector to play the clip there at once, instead of what it played: if the file isn't on it, it streams over Wi-Fi from a projector that has it and a copy is cached while there is room (cached copies are cleared first when space is needed; "Keep here" keeps one for good). Clips can be renamed, and each projector shows in its own colour
  ro: Biblioteca video: fiecare clip din cameră apare o singură dată, cu un comutator pentru fiecare proiector. Atinge un proiector ca să redai clipul acolo imediat, în locul celui de dinainte: dacă fișierul nu e pe el, se redă prin Wi-Fi de pe un proiector care îl are și se păstrează o copie în cache cât timp e loc (copiile din cache se șterg primele când e nevoie de spațiu; „Păstrează aici” o păstrează definitiv). Clipurile pot fi redenumite, iar fiecare proiector apare în culoarea lui
- en: Every projector now starts with the Polyorama logo and boot animation instead of the maker's, rooted or not (HY300 included)
  ro: Fiecare proiector pornește acum cu sigla și animația Polyorama în locul celor ale producătorului, cu sau fără root (inclusiv HY300)
- en: The physical room plan shows the room's real projectors by itself: each gets its marker, with its own number, name and colour, in front of the wall its picture is on; you only drag it to where it really stands. "Match projectors" appears only when something is left to match
  ro: Planul fizic al camerei arată singur proiectoarele reale ale camerei: fiecare își primește marcajul, cu numărul, numele și culoarea lui, în fața peretelui pe care îi este imaginea; îl tragi doar acolo unde stă de fapt. „Asociază proiectoarele” apare doar când a rămas ceva de asociat
- en: The HY350 Max has its own measured lens (throw 1.0) for Auto align and in the 3D plan, where a linked HY350 Max is now drawn as one
  ro: HY350 Max are propria lentilă măsurată (raport de proiecție 1,0) pentru alinierea automată și în planul 3D, unde un HY350 Max asociat este acum desenat ca atare

## 2026-11-15
- en: Picture corners: "Turn off" and "Square again" now change the picture at once, without moving a corner first
  ro: Colțurile imaginii: „Oprește” și „Din nou dreaptă” schimbă acum imaginea imediat, fără a muta întâi un colț
- en: The 3D plan fills in a linked projector's tilt and upside-down mounting from its tilt sensor, and with a camera its direction to the wall, once and by itself; the HY450 is drawn with its measured lens
  ro: Planul 3D completează singur, o singură dată, înclinarea și montarea cu susul în jos a unui proiector asociat, din senzorul lui de înclinare, iar cu cameră și direcția față de perete; HY450 este desenat cu lentila măsurată
- en: Auto align on a wall with only the projector's camera squares the picture by the tilt sensor; the camera only gives the sideways angle (its up/down angle was several degrees off)
  ro: Alinierea automată pe un perete care are doar camera proiectorului îndreaptă imaginea după senzorul de înclinare; camera dă doar unghiul lateral (unghiul ei sus/jos era greșit cu câteva grade)
- en: Auto align on the HY450 and HY350 uses the lens as measured (a wider picture, centred on the lens), so its corners fit the wall better
  ro: Alinierea automată pe HY450 și HY350 folosește lentila așa cum a fost măsurată (imagine mai lată, centrată pe lentilă), deci colțurile se potrivesc mai bine pe perete
- en: A rooted HY300 or HY350 that joined Wi-Fi as WPA3 only now also uses the home's WPA2-only access points
  ro: Un HY300 sau HY350 cu root care a intrat în Wi-Fi doar ca WPA3 folosește acum și punctele de acces doar WPA2 ale casei
- en: The Polyorama boot splash now also plays on rooted 1080p HY350 projectors
  ro: Animația de pornire Polyorama rulează acum și pe proiectoarele HY350 1080p cu root
- en: HY300-family projectors: a short press on Power (remote or projector button) turns the lamp off or on at once; hold it to shut down
  ro: Proiectoarele din familia HY300: o apăsare scurtă pe Power (telecomandă sau butonul proiectorului) stinge sau aprinde lampa imediat; ține-l apăsat ca să oprești
- en: A room can hold up to 12 projectors (was 6), so a seventh one gets its own number instead of a second number 1
  ro: O cameră poate avea până la 12 proiectoare (erau 6), așa că al șaptelea primește un număr propriu în loc de un al doilea 1

## 2026-11-14
- en: Wi-Fi networks: if a password saved as WPA2 doesn't connect, the wall tries it as WPA3 too; the last row opens Android's own Wi-Fi screen
  ro: Rețele Wi-Fi: dacă o parolă salvată ca WPA2 nu se conectează, peretele o încearcă și ca WPA3; ultimul rând deschide ecranul Wi-Fi al lui Android
- en: Two projectors with the same number fix themselves: the one that was in the home first keeps it, the new one takes the next free number and shows it
  ro: Două proiectoare cu același număr se corectează singure: cel care era deja în casă îl păstrează, cel nou ia următorul număr liber și îl arată
- en: VMS-1 is much louder (four times the level): its mix only used a tenth of what the output can give
  ro: VMS-1 se aude mult mai tare (nivel de patru ori mai mare): mixul lui folosea doar o zecime din cât poate da ieșirea
- en: VMS-1 from the phone: what you draw on a pattern stays. A stroke used to reach the walls late and without its beginning, and the phone was then put back to what the walls had
  ro: VMS-1 de pe telefon: ce desenezi în ritm rămâne. O trăsătură ajungea la pereți târziu și fără început, iar telefonul revenea apoi la ce aveau pereții
- en: VMS-1: the bass has a pattern of its own. Draw its line with a finger or write it with the remote; with Record on, the notes and slides you play and the handles you move are kept and play back by themselves
  ro: VMS-1: basul are propriul ritm. Desenează-i linia cu degetul sau scrie-o cu telecomanda; cu Înregistrare pornită, notele și glisările cântate și reglajele mișcate rămân în ritm și se repetă singure
- en: VMS-1: the bass's pattern is drawn as strings; press a handle that moves by itself to switch its movement off and on; with Record on, the first note starts the beat and a held note is recorded for as long as it is held
  ro: VMS-1: ritmul basului e desenat ca niște corzi; apasă un reglaj care se mișcă singur ca să-i oprești sau pornești mișcarea; cu Înregistrare pornită, prima notă pornește ritmul, iar o notă ținută se înregistrează cât e ținută
- en: VMS-1 drums: draw hits across the pattern with one stroke of a finger, and press a voice's name to switch it off for a while
  ro: VMS-1 tobe: desenează bătăi pe ritm dintr-o singură mișcare a degetului și apasă numele unei voci ca s-o oprești o vreme
- en: VMS-1 drums: a step is a hit or silent, and a stroke paints whichever voices the finger passes; accents have a row of their own under the voices, where a step makes every hit on it harder
  ro: VMS-1 tobe: un pas e bătaie sau liniște, iar o mișcare a degetului desenează pe vocile peste care trece; accentele au rândul lor sub voci, unde un pas face mai tari toate bătăile de pe el
- en: VMS-1: the walls of a room are one instrument. One wall is heard (the one with the best sound output), each wall shows a picture of its own, and the remote's cursor goes from wall to wall
  ro: VMS-1: pereții unei camere sunt un singur instrument. Un perete se aude (cel cu cea mai bună ieșire de sunet), fiecare perete arată propria imagine, iar cursorul telecomenzii trece de la un perete la altul
- en: VMS-1 on the phone: the word beside Play (Phone / Walls) turns the phone into a control surface for the walls' instrument; everything on its screen then plays the room
  ro: VMS-1 pe telefon: cuvântul de lângă Play (Telefon / Pereți) face din telefon o suprafață de control pentru instrumentul de pe pereți; tot ce e pe ecran cântă atunci în cameră
- en: VMS-1 is an instrument of its own in the phone's library; the older instrument is now called Experimental synth
  ro: VMS-1 e un instrument de sine stătător în biblioteca telefonului; instrumentul mai vechi se numește acum Sintetizator experimental
- en: VMS-1 on the phone: a touch on the bass's pictures no longer changes the drum pattern
  ro: VMS-1 pe telefon: o atingere pe imaginile basului nu mai schimbă ritmul tobelor
- en: Home on the remote is the main menu from anything: whatever runs is left on every wall at once. Back still opens the menu over what runs
  ro: Home de pe telecomandă duce la meniul principal de oriunde: ce rulează se oprește imediat pe toți pereții. Back deschide în continuare meniul peste ce rulează
- en: VMS-1: the wall with the best sound output is the one heard, also when a sound card or speaker is connected later; among built-in speakers a HY450 comes before a HY300
  ro: VMS-1: se aude peretele cu cea mai bună ieșire de sunet, și când o placă de sunet sau o boxă e conectată mai târziu; dintre difuzoarele proprii, HY450 e înaintea lui HY300
- en: Phone: the volume keys turn the room up and down on every screen, except where the phone itself makes the sound
  ro: Telefon: tastele de volum schimbă volumul camerei pe orice ecran, mai puțin acolo unde sunetul e făcut chiar de telefon

## 2026-11-13
- en: VMS-1, a new instrument under Create: a drum machine (eight voices, a 16-step pattern) and a bass, each shown as its live sound; shape them on the picture, with the remote or on the phone
  ro: VMS-1, un instrument nou la Creează: o mașină de tobe (opt voci, un ritm în 16 pași) și un bas, fiecare arătat prin sunetul lui viu; le modelezi pe imagine, cu telecomanda sau pe telefon
- en: Wi-Fi always stays fully awake; the "Keep Wi-Fi awake" setting is gone
  ro: Wi-Fi-ul rămâne mereu complet treaz; setarea „Wi-Fi mereu treaz” a dispărut
- en: Settings › Connection › Wi-Fi networks: every network once, the password typed with the remote, one join for all its access points
  ro: Setări › Conexiune › Rețele Wi-Fi: fiecare rețea o singură dată, parola scrisă cu telecomanda, o conectare pentru toate punctele ei de acces
- en: No more superuser notices on the wall
  ro: Nu mai apar notificări de superuser pe perete
- en: Set up on a HY450 roots the slot the projector runs from and never switches it to its second slot (that could leave it stuck at the logo)
  ro: Configurarea pe un HY450 face root pe slotul din care rulează proiectorul și nu-l mai mută pe al doilea slot (asta îl putea bloca la logo)
- en: Set up also replaces the power-on logo on projectors whose logo is 1280x720
  ro: Configurarea înlocuiește logo-ul de pornire și pe proiectoarele cu logo de 1280x720

## 2026-11-12
- en: A projector set up with the Provisioner opens Polyorama and its boot splash from the very first start
  ro: Un proiector pregătit cu Provisioner pornește direct în Polyorama, cu ecranul de pornire Polyorama, de la prima pornire
- en: The lamp no longer stays off after a start when a command arrives while it measures the room's light
  ro: Lampa nu mai rămâne stinsă la pornire dacă vine o comandă cât timp măsoară lumina din cameră
- en: After a start the lamp no longer goes dark to measure the room's light: it measures with the lamp on while the menu or a dim scene shows
  ro: După pornire lampa nu se mai stinge ca să măsoare lumina din cameră: măsoară cu lampa aprinsă cât timp se vede meniul sau o scenă întunecată

## 2026-11-11

- en: Projectors aimed at the ceiling or the floor (within 30° of straight up or down) place themselves. They show the sky (Sun, Moon) or the Jungle's canopy and ferns; in other scenes they go dark and their lamp turns off.
  ro: Proiectoarele îndreptate spre tavan sau podea (la cel mult 30° de vertical) se așază singure. Arată cerul (Soare, Lună) sau coroanele și ferigile Junglei; în celelalte scene rămân întunecate și lampa li se stinge.
- en: Left/Right on the remote no longer change the scene: with several projectors they move the controls and the menu to the projector beside it (its number shows small in its corner). Scenes are chosen from the menu.
  ro: Stânga/Dreapta pe telecomandă nu mai schimbă scena: cu mai multe proiectoare mută controlul și meniul pe proiectorul de alături (numărul lui apare mic, în colț). Scena se alege din meniu.

## 2026-11-10

- en: Bass has a continuous signal journey across sources, note envelope, filter and space, with direct graphic controls, overview and stage cameras, shared visual timing and honest observed output. Other instrument families keep their existing views.
  ro: Basul are un traseu continuu prin surse, anvelopa notei, filtru și spațiu, cu manipulare directă, vedere de ansamblu și etape, timp vizual comun și ieșire măsurată. Celelalte instrumente își păstrează vizualizările.

- en: Phone visuals have direct stage buttons and complete portrait diagrams; Explore shows readable detail, while Spectacle removes technical annotations. Visual sampling and encoding leave the music lock, with less callback analysis and drawing allocation.
  ro: Vizualizările au butoane directe pentru etape și diagrame complete pe telefon; Explore arată detaliile, iar Spectacle elimină adnotările tehnice. Eșantionarea și codarea ies din lock-ul muzical, cu mai puțină analiză în callback și alocare la desen.

- en: Lamp-off instruments stop drawing and suspend audio after quiet idle, retaining notes and effects settings; keys, playback or lamp-on resume the sound.
  ro: Instrumentele cu lampa stinsă opresc desenul și suspendă audio după repaus liniștit, păstrând notele și efectele; clapele, redarea sau aprinderea reiau sunetul.

- en: Coarse legacy audio outputs have room for an adaptive buffer and react to the first settled underrun; fast low-latency outputs keep their existing settings.
  ro: Ieșirile audio vechi au loc pentru un buffer adaptiv și reacționează la prima întrerupere după stabilizare; ieșirile low-latency își păstrează setările.

- en: Phone signal visuals use the portrait composition and a sharp canvas, with headers clear of the controls.
  ro: Vizualizările telefonului folosesc compoziția portret și un canvas clar, cu titlurile separate de comenzi.

- en: Projector vector paths use hardware Canvas while cached text bypasses the GPU glyph atlas.
  ro: Traseele vectoriale folosesc Canvas accelerat hardware, iar textul memorat ocolește atlasul de glife al GPU-ului.

- en: Visual state preparation and network encoding no longer block instrument drawing or hold the music lock; immutable note data is reused when sounds change.
  ro: Pregătirea cadrelor și codarea răspunsurilor nu mai blochează desenul sau lock-ul muzical; datele notelor sunt reutilizate când se schimbă sunetul.

- en: Instrument visuals reuse unchanged song data and draw at a bounded cadence, leaving more time for MIDI and audio; projector text is cached for stable rendering.
  ro: Vizualizările reutilizează datele piesei și limitează ritmul de desen, lăsând mai mult timp pentru MIDI și audio; textul proiectoarelor este memorat pentru afișare stabilă.

- en: Instrument selection reaches visual walls through the live channel; idle chord voices render safely.
  ro: Selecția instrumentului ajunge la pereți prin canalul live; vocile de acorduri se afișează corect și fără note ținute.

- en: Instrument projectors use a native vector renderer, follow pitch changes and observe sound from its synthesis wall.
  ro: Proiectoarele instrumentului folosesc desen vectorial nativ, urmăresc schimbările de pitch și citesc semnalul de la peretele care îl sintetizează.

- en: Auto align on a ceiling-mounted HY450 no longer turns the keystone the wrong way; HY450s with the newer tilt chip read their position right
  ro: Alinierea automată pe un HY450 montat pe tavan nu mai corectează în sens invers; HY450 cu senzorul de înclinare mai nou își citesc corect poziția

## 2026-11-09

- en: Replaced the instrument’s projector visuals with the vector signal atlas: live selected instrument, real preset structure, shared signal flow and distributed processing stages.
  ro: Am înlocuit vizualizările instrumentului de pe proiectoare cu atlasul vectorial: instrumentul selectat în timp real, structura reală a timbrului, flux comun și etape distribuite între pereți.

- en: In a bright room, someone walking in no longer turns the lamp on (setting "Wake only when the room is"); the room's light (dark, dim, bright) is measured by the Kinect with the lamp off and shown in Home Assistant
  ro: Într-o cameră luminoasă, cine intră nu mai aprinde lampa (setarea „Pornește doar când camera e”); lumina din cameră (întuneric, penumbră, luminos) e măsurată de Kinect cu lampa stinsă și apare în Home Assistant
- en: After a power cut, a projector in a bright room keeps its lamp off (same setting as for someone walking in)
  ro: După o pană de curent, un proiector într-o cameră luminoasă își ține lampa stinsă (aceeași setare ca la intrarea cuiva)
- en: A Kinect that stops sending images is reset by the projector itself, no unplugging
  ro: Un Kinect care nu mai trimite imagini e resetat de proiector singur, fără să-l scoți din priză
- en: Auto focus finds the focus even when the picture is far out of it, and says so when it can't instead of reporting success
  ro: Focalizarea automată găsește focusul și când imaginea e foarte neclară, iar când nu reușește spune asta în loc să raporteze succes
- en: Auto align sits next to Auto focus (Settings and the calibration card)
  ro: Alinierea automată stă lângă Focalizarea automată (Setări și cardul de calibrare)
- en: The HY450 can turn its picture for a ceiling mount (setting "Orientation": front, rear, ceiling, rear ceiling)
  ro: HY450 își poate întoarce imaginea pentru montarea pe tavan (setarea „Orientare”: față, spate, tavan, spate tavan)
- en: Auto align works without a Kinect on the HY450, with the projector's own camera; an "Upside down" button next to Turn
  ro: Alinierea automată merge și fără Kinect pe HY450, cu camera proiectorului; buton „Cu susul în jos” lângă Rotește
- en: The browser signal atlas connects its views with animated signal flow and adds clear visual responses for every sound control, including Drive, Chorus and Level.
  ro: Atlasul de semnal din browser conectează ecranele printr-un flux animat și explică vizual fiecare control al sunetului, inclusiv Drive, Chorus și Level.

- en: The browser signal atlas now adapts three vector views to drums, bass, chords and lead, using AMY preset/sample data and measured per-track audio output.
  ro: Atlasul de semnal din browser adaptează trei ecrane vectoriale pentru tobe, bass, acorduri și lead, folosind datele presetărilor și sample-urilor AMY și ieșirea audio măsurată pe fiecare pistă.

- en: Added a separate browser light study with interactive 3D oscillator fibres, filtering, envelopes and optional AMY sound.
  ro: Am adăugat un studiu vizual separat în browser, cu fibre 3D interactive pentru oscilatoare, filtrare, anvelope și sunet AMY opțional.

- en: Fixed Visuals failing to open in the phone instrument: the offline page now loads its bundled renderer.
  ro: Vizualizarea se deschide acum în instrumentul de pe telefon: pagina offline încarcă rendererul inclus în aplicație.

- en: Instrument light-flow visualization adds Spectacle and Explore, pinned instruments, passive audio observation and layouts for up to ten walls, also on phone and web.
  ro: Vizualizarea instrumentului adaugă Spectacol și Explorare, fixarea instrumentului, observare audio pasivă și distribuție pe până la zece pereți, inclusiv pe telefon și web.

## 2026-11-08

- en: The phone keeps its own copy of the Library: with the projectors off, scenes, Archaeology, art and music visuals still play on the phone
  ro: Telefonul își păstrează o copie a Bibliotecii: cu proiectoarele oprite, scenele, Arheologia, arta și vizualizările muzicale merg în continuare pe telefon
- en: Music visuals start from black, never from projectM's logo; Archaeology plays on the phone, and the phone's menus name the real artefacts, collections and stories
  ro: Vizualizările muzicale pornesc din negru, niciodată din logo-ul projectM; Arheologia rulează pe telefon, iar meniurile telefonului numesc artefactele, colecțiile și poveștile reale
- en: Selecting measures in Compose now sets the playback loop directly; the separate whole-phrase and loop buttons are gone.
  ro: Selectarea măsurilor în Compune stabilește direct bucla de redare; butoanele separate pentru fraza întreagă și buclă au dispărut.
- en: Jam keeps all four track controls visible on short screens; Undo removes a recorded take without stopping the loop.
  ro: Jam păstrează vizibile comenzile celor patru piste pe ecrane mici; Undo elimină o înregistrare fără să oprească bucla.
- en: The instrument separates Compose and Jam, launches pattern variations, repeats selected measures with a visible loop range, and uses exclusive Solo while preserving track mutes.
  ro: Instrumentul separă Compune și Jam, lansează variații, repetă măsurile alese cu un interval vizibil și izolează o singură pistă prin Solo, păstrând stările Mute.
- en: Mercury answers with a crown of liquid lobes that rise and sink with its voice (as Unwind's ring does when you clench); while it listens, your voice draws its ring inward
  ro: Mercur răspunde cu o coroană de lobi lichizi care urcă și coboară cu vocea lui (ca inelul din Relaxare când strângi din dinți); cât te ascultă, vocea ta îi trage inelul spre interior
- en: HY450: picture mode, brightness, contrast, saturation, hue, sharpness and colour now show the projector's real values and changes reach the picture
  ro: HY450: modul imaginii, luminozitatea, contrastul, saturația, nuanța, claritatea și culoarea arată acum valorile reale ale proiectorului, iar modificările ajung la imagine

## 2026-11-07
- en: The entity moves like a god: smooth, slow strokes at the pace of its sentences (no more twitching on every syllable, no stutter on the wall or the phone); the Eternal is larger, rises and opens its arms as it speaks; Mercury speaks with waves turning round it and drops of itself thrown out and falling back
  ro: Entitatea se mișcă precum un zeu: mișcări line și lente, în ritmul frazelor (nu mai tresare la fiecare silabă, nu mai sacadează pe perete sau pe telefon); Eternul e mai mare, se înalță și își deschide brațele când vorbește; Mercur vorbește cu valuri care se rotesc pe el și picături din el aruncate și căzute înapoi
- en: The entity performs when it speaks: it draws itself up and comes forward, gestures on each phrase (The Visitor), sends its worlds racing and light down its body (The Eternal), bears down with its iris (Red Eye) or swims up to the glass (Abyss); a newly chosen avatar no longer shows a black screen at first (its model downloads ahead, Mercury meanwhile); Abyss is always the firefly squid, never the old jellyfish
  ro: Entitatea joacă atunci când vorbește: se înalță și vine în față, gesticulează la fiecare frază (Vizitatorul), își grăbește lumile și trimite lumină pe corp (Eternul), se apleacă asupra ta cu irisul (Ochiul roșu) sau înoată până la geam (Abis); un avatar nou ales nu mai arată la început un ecran negru (modelul se descarcă dinainte, Mercur între timp); Abis e mereu calmarul licurici, niciodată vechea meduză
- en: Web UI, Room setup: the projector section is now "Projector settings", one tidy list (alignment with Auto align first, then power, picture, apps and heat limits) instead of nested cards
  ro: Interfața web, Configurare cameră: secțiunea proiectorului se numește acum „Setări proiector”, o singură listă ordonată (întâi alinierea cu Aliniere automată, apoi alimentare, imagine, aplicații și limite de temperatură) în loc de carduri imbricate
- en: The entity has two new avatars: The Eternal, a four-armed being of painted light building a galaxy, and The Visitor, a grey alien that walks out of the dark to look at you; their models download on first use
  ro: Entitatea are două avataruri noi: Eternul, o ființă cu patru brațe din lumină pictată care construiește o galaxie, și Vizitatorul, un extraterestru cenușiu care iese din întuneric și se uită la tine; modelele lor se descarcă la prima folosire
- en: The entity: a voice assistant that appears on the wall when called (from Discover, the phone or Home Assistant) and answers aloud through fono; three avatars to choose in Room > The entity: Mercury, Red Eye and Abyss
  ro: Entitatea: un asistent vocal care apare pe perete când e chemat (din Descoperă, de pe telefon sau din Home Assistant) și răspunde cu voce prin fono; trei avataruri de ales în setările camerei (The entity): Mercur, Ochiul roșu și Abis
- en: Jungle: a new Plants entry, Forest by day: an old spruce forest against a low sun, rendered like a film all around the room, its canopy moving in the wind and mist drifting in the light; the plants now download when first needed, so the app is 5 MB smaller
  ro: Jungla: o nouă opțiune la Plante, Pădure ziua: un molidiș bătrân în lumina unui soare jos, randat ca un film de jur împrejurul camerei, cu coroanele mișcate de vânt și ceață care plutește în lumină; plantele se descarcă la prima folosire, așa că aplicația e cu 5 MB mai mică
- en: Phone app: star anything (scenes, games, apps, art, visuals) as a room favourite; the app takes the colour of the wall you control; the instrument plays on the walls with one tap
  ro: Aplicația de telefon: orice (scene, jocuri, aplicații, artă, vizualizări) poate fi favorită pentru toată camera; aplicația ia culoarea peretelui pe care îl controlezi; instrumentul pornește pe pereți dintr-o atingere
- en: A scene started after the instrument now replaces it on every wall; the instrument no longer flashes "Room instrument unavailable" while it opens
  ro: O scenă pornită după instrument îl înlocuiește acum pe toți pereții; instrumentul nu mai afișează „Instrumentul camerei nu este disponibil” cât se deschide
- en: Phone app: "Play on this phone" for scenes, moods, art, the video playlist and music visuals, drawn by the walls' own renderer (swipe to the next wall, clip, work or visual)
  ro: Aplicația de telefon: „Pornește pe acest telefon” pentru scene, atmosfere, artă, lista video și vizualizări muzicale, desenate de același motor ca pe pereți (glisează la următorul perete, clip, lucrare sau vizualizare)

## 2026-11-06
- en: Archaeology: each wall shows its own artefact; picking one another wall shows swaps the two
  ro: Arheologie: fiecare perete arată alt artefact; dacă alegi unul aflat pe alt perete, cele două se schimbă între ele
- en: Archaeology: the first artefacts download in the background after start, so the first visit doesn't wait
  ro: Arheologie: primele artefacte se descarcă în fundal după pornire, ca prima vizită să nu aștepte
- en: Automatic updates: choose Production, Beta or Off in Settings › System
  ro: Actualizări automate: alegeți Producție, Beta sau Oprit în Setări › Sistem
- en: Archaeology in Discover: 30 museum artefacts in 3D at real size, turned with the remote, seen in depth as you move
  ro: Arheologie în Descoperă: 30 de artefacte de muzeu în 3D, la mărime reală, rotite din telecomandă, văzute în relief când vă mișcați
- en: Polyorama boot animation on rooted HY450 projectors
  ro: Animația de pornire Polyorama pe proiectoarele HY450 cu root
- en: Auto focus on the HY450 with the projector's own camera
  ro: Focalizare automată pe HY450 cu camera proprie a proiectorului

## 2026-11-05
- en: Auto align: the camera keeps the picture square and level on the wall, even after the projector is moved
  ro: Aliniere automată: camera păstrează imaginea dreaptă și la nivel pe perete, chiar dacă proiectorul e mutat

## 2026-11-03
- en: Învățăm, a school on the wall for children (reading and maths, honest points)
  ro: Învățăm, o școală pe perete pentru copii (citit și matematică, puncte cinstite)
- en: The Moon and the Cemetery sky look photographed
  ro: Luna și cerul din Cimitir arată ca fotografiate

## 2026-11-02
- en: Travellers is the default scene; the DualShock 4 pad is the room's remote; Muse S "Unwind" relaxation
  ro: Călători este scena implicită; controlerul DualShock 4 e telecomanda camerei; relaxare „Unwind" cu Muse S
- en: Instruments: play together from phones, the web and the walls; MIDI keyboards play at once
  ro: Instrumente: cântați împreună de pe telefoane, web și pereți; claviaturile MIDI cântă imediat
- en: The lamp never stays on indefinitely (120 min after the last real use)
  ro: Lampa nu mai rămâne aprinsă la nesfârșit (120 min după ultima folosire reală)

## 2026-10-31
- en: Auto keystone from the tilt sensor on both models; light painting with the Kinect
  ro: Corecție trapez automată din senzorul de înclinare pe ambele modele; pictură cu lumină cu Kinect

## 2026-10-30
- en: Bluetooth devices: pair speakers, headphones, pads and the Muse headband from the phone, the web or the wall
  ro: Dispozitive Bluetooth: asociați boxe, căști, controlere și banda Muse de pe telefon, web sau perete

## 2026-10-29
- en: Stick Fight, a Kinect boxing game; Cimitir with rising skeletons; 18+ lock with a PIN
  ro: Stick Fight, un joc de box cu Kinect; Cimitir cu schelete care se ridică; blocare 18+ cu PIN

## 2026-10-27
- en: Art gallery, a web UI in modules, the room plan shared by the cluster, music visuals
  ro: Galerie de artă, interfață web pe module, planul camerei comun clusterului, vizualizări muzicale
