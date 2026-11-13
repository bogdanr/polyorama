# Polyorama changelog
The main things each update brings, newest first. One section per date (UTC, the date in the
version name: `2026.11.06-g69f521ff`). Every user-visible change gets one short line in English
and in Romanian:

    - en: What changed, in a few words
      ro: Ce s-a schimbat, în câteva cuvinte

`tools/release/publish_update.py` puts the lines newer than the channel's previous release into
the update (the wall shows them when it asks, the web UI under System); the GitHub release uses
the same text. Fixes nobody would notice don't need a line.

## 2026-11-13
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
