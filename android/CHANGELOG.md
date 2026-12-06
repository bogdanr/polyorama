# Polyorama changelog
The main things each update brings, newest first. One section per date (UTC, the date in the
version name: `2026.11.06-g69f521ff`). Every user-visible change gets one short line in English
and in Romanian:

    - en: What changed, in a few words
      ro: Ce s-a schimbat, în câteva cuvinte

`tools/release/publish_update.py` puts the lines newer than the channel's previous release into
the update (the wall shows them when it asks, the web UI under System); the GitHub release uses
the same text. Fixes nobody would notice don't need a line.

## 2026-12-06
- en: The SMC-PAD's pad lights follow the preset and bank the pad is on (after SHIFT + a pad, OCTAVE or TRANSPOSE), and going back to one it already showed is instant
  ro: Luminile padurilor de pe SMC-PAD urmează presetul și banca pe care e padul (după SHIFT + un pad, OCTAVE sau TRANSPOSE), iar revenirea la una deja afișată e imediată

## 2026-12-05
- en: Settings › Connections shows the address each service answers at (on the web, the phone and the wall). When fono was found on the network over Wyoming, it says so: speech works there without a key, and the key you saved is checked against fono's own API, so you see whether it is accepted or refused.
  ro: Setări › Conexiuni arată adresa la care răspunde fiecare serviciu (pe web, pe telefon și pe perete). Când fono a fost găsit în rețea prin Wyoming, o spune: acolo vorbirea merge fără cheie, iar cheia salvată e verificată la API-ul propriu al fono, ca să vezi dacă e acceptată sau refuzată.
- en: Moods are sharper. The finishing pass every mood goes through (colour grade, soft highlights, grain) took 15 of the 35 ms a frame gets on the slowest projector; it takes 6 now and looks the same, with black still exactly black. The time saved goes to the picture: a projector now draws a mood's background as large as still keeps its frame rate (70 % or full size instead of always half). Fireflies went from half size to 70 %, Deep sea to full size, Northern lights from 35 % to half.
  ro: Atmosferele sunt mai clare. Trecerea finală prin care trece orice atmosferă (gradarea culorii, luminile domolite, granulația) lua 15 din cele 35 ms ale unui cadru pe cel mai lent proiector; acum ia 6 și arată la fel, iar negrul rămâne exact negru. Timpul câștigat merge la imagine: proiectorul desenează acum fundalul unei atmosfere cât de mare se poate fără să piardă cadența (70 % sau mărime întreagă, nu mereu jumătate). Licuricii au trecut de la jumătate la 70 %, Adâncul mării la mărime întreagă, Aurora de la 35 % la jumătate.
- en: New for mood makers: a sprite can show what is behind it, bent (`behind()`), so drops, lenses, bubbles and hot air are drawn sharp at full size and cost almost nothing. The rain example uses it: every drop is a crisp little lens over a blurred city, with glow, at 20 fps.
  ro: Nou pentru cei care fac atmosfere: un sprite poate arăta ce e în spatele lui, îndoit (`behind()`), așa că picăturile, lentilele, bulele și aerul fierbinte sunt desenate clar, la mărime întreagă, și nu costă aproape nimic. Exemplul cu ploaie îl folosește: fiecare picătură e o mică lentilă clară peste un oraș în ceață, cu strălucire, la 20 fps.
- en: The Studio's rain example is now a real wet window: every drop is a small lens that bends the city lights behind it, runs down the glass and leaves a trail. A mood asked for with rain, glass or city lights starts from it. The assistant now keeps what an example already does well and changes only what you asked for. Examples that looked right on the wall but broken in the browser preview are fixed.
  ro: Exemplul cu ploaie din Studio e acum un geam ud adevărat: fiecare picătură e o mică lentilă care îndoaie luminile orașului din spate, curge pe geam și lasă o dâră. O atmosferă cerută cu ploaie, geam sau luminile orașului pornește de la el. Asistentul păstrează acum ce face deja bine un exemplu și schimbă doar ce ai cerut. Exemplele care arătau bine pe perete, dar stricat în previzualizarea din browser, sunt reparate.
- en: Making a mood in the Studio is several times faster: the assistant writes the whole mood at once, starts from the example closest to what you asked, and is shown how it looks on the walls and how fast the projector plays it after every change, without asking. It also knows what each thing costs on the projector, so the first version usually fits. The Studio's top bar names the assistant in use.
  ro: Crearea unei atmosfere în Studio e de câteva ori mai rapidă: asistentul scrie toată atmosfera dintr-o dată, pornește de la exemplul cel mai apropiat de ce ai cerut și vede după fiecare schimbare cum arată pe pereți și cât de repede o redă proiectorul, fără să ceară. Știe și cât costă fiecare lucru pe proiector, așa că prima versiune de obicei se potrivește. Bara de sus a Studioului numește asistentul folosit.
- en: The Studio asks its assistant for less at every step: shorter rules, and older steps of the chat (an earlier version of a file, an example read before) are no longer sent again. An assistant with a small allowance, like Groq's free plan, now finishes a mood: the Studio fits its requests to what the service says it takes, and Groq no longer cuts files in the middle.
  ro: Studioul cere mai puțin asistentului la fiecare pas: reguli mai scurte, iar pașii vechi ai conversației (o versiune mai veche a unui fișier, un exemplu citit înainte) nu mai sunt trimiși din nou. Un asistent cu o limită mică, precum planul gratuit de la Groq, termină acum o atmosferă: Studioul își potrivește cererile la cât spune serviciul că primește, iar Groq nu mai taie fișierele la mijloc.
- en: The AI that makes moods in the Studio is now the room's assistant: choose it once in Settings › Connections and every phone and computer of the home can use the Studio with nothing to type there. If fono is connected for the voice, its assistant is one tap; or add a key from OpenRouter, Groq, Claude, OpenAI or Gemini, or the address of your own Ollama. Each service keeps its own model, so switching between them never mixes them up. The key is kept on the projectors and never shown again. A key already saved in a browser keeps working there and can be made the room's with one tap in the Studio's Connections.
  ro: AI-ul care face atmosfere în Studio e acum asistentul camerei: îl alegi o singură dată în Setări › Conexiuni și orice telefon sau calculator din casă poate folosi Studioul fără să tasteze nimic acolo. Dacă fono e conectat pentru voce, asistentul lui e la o atingere; sau adaugi o cheie de la OpenRouter, Groq, Claude, OpenAI ori Gemini, sau adresa propriului Ollama. Fiecare serviciu își păstrează modelul lui, așa că trecerea de la unul la altul nu le amestecă. Cheia rămâne pe proiectoare și nu mai e arătată. O cheie salvată deja într-un browser merge în continuare acolo și poate deveni a camerei cu o atingere în Conexiunile Studioului.
- en: A lamp no longer comes on, or stays on, for furniture: the Kinect counts as a person only something that has moved (0.4 m, in the last half hour), learns the empty room again by itself after it was moved, and a moment without the Kinect's word no longer lights every wall as if someone had walked in
  ro: Lampa nu se mai aprinde și nu mai rămâne aprinsă pentru mobilă: Kinectul socotește om doar ce s-a mișcat (0,4 m, în ultima jumătate de oră), învață singur din nou camera goală după ce a fost mutat, iar o clipă fără vești de la Kinect nu mai aprinde toți pereții ca și cum ar fi intrat cineva
- en: A lamp is never lit with the fan stopped: on projectors with a fan switch the fan is checked every second while the lamp is on and switched back on; if it still doesn't turn, the lamp goes off
  ro: Lampa nu stă niciodată aprinsă cu ventilatorul oprit: pe proiectoarele cu comutator de ventilator, acesta e verificat în fiecare secundă cât lampa e aprinsă și repornit; dacă tot nu se învârte, lampa se stinge
- en: Remote keys inside Plex, YouTube and other apps now count as use on every projector, so the lamp doesn't go off while you browse; a paused video in an empty room goes dark after the usual idle time, and any key brings it back
  ro: Tastele telecomenzii în Plex, YouTube și alte aplicații contează acum ca folosire pe orice proiector, deci lampa nu se stinge cât navighezi; un video pe pauză într-o cameră goală se stinge după timpul obișnuit de inactivitate și orice tastă îl aduce înapoi

## 2026-12-04
- en: Hold < on the SMC-PAD for 3 seconds to go back to the menu from anywhere: a scene, YouTube or another app, VMS-1, the synth. After a second a home sign shows, its ring filling until the menu comes; let go before that and nothing happens. A short press of < does what it did
  ro: Ține apăsat < pe SMC-PAD 3 secunde ca să revii la meniu de oriunde: o scenă, YouTube sau altă aplicație, VMS-1, sintetizatorul. După o secundă apare o casă cu un cerc care se umple până vine meniul; dacă îl lași înainte nu se întâmplă nimic. O apăsare scurtă pe < face ce făcea
- en: Up and Down on the remote no longer swap the running scene (art, the ghosts, the cemetery…) for one from another mood: they are kept for what happens inside a scene. Change the scene from the menu
  ro: Sus și Jos pe telecomandă nu mai schimbă scena care rulează (arta, fantomele, cimitirul…) cu una din altă stare: rămân pentru ce se întâmplă în scenă. Scena se schimbă din meniu
- en: When the SMC-PAD's < or > moves the remote to a wall showing YouTube, Plex or another app, that wall shows its number and frame (as Identify does), so you can see where the pad now goes
  ro: Când < sau > de pe SMC-PAD mută telecomanda pe un perete care arată YouTube, Plex sau altă aplicație, peretele își arată numărul și rama (ca la Identificare), ca să vezi unde merge acum padul
- en: The SMC-PAD no longer moves the remote to another wall when < and > are pressed together for its help a little slowly, and while a video keeps its projector dark its presses go to the wall playing the video
  ro: SMC-PAD nu mai mută telecomanda pe alt perete când < și > sunt apăsate împreună puțin mai încet pentru ajutor, iar cât un clip îi ține proiectorul stins apăsările merg la peretele care redă clipul
- en: Under YouTube, Plex, HBO Max, Netflix and the other video apps the Kinect takes two depth frames a second instead of thirty, still counting people (its depth camera keeps running): it used about a quarter of a processor core there, now about a twentieth. A projector without a Kinect no longer runs the Kinect's part of Polyorama (about 30 MB of memory back on the 1 GB projectors); plugging a Kinect in starts it within seconds
  ro: Sub YouTube, Plex, HBO Max, Netflix și celelalte aplicații video, Kinectul ia două cadre de adâncime pe secundă în loc de treizeci și numără în continuare oamenii (camera de adâncime rămâne pornită): folosea cam un sfert dintr-un nucleu acolo, acum cam o douăzecime. Un proiector fără Kinect nu mai rulează partea de Kinect a Polyorama (cam 30 MB de memorie recuperați pe proiectoarele cu 1 GB); un Kinect conectat o pornește în câteva secunde
- en: The SMC-PAD works while its own projector is dark: when a video on another wall has switched the other lamps off (or its lamp is off while another wall is in use), its presses reach the active wall instead of being lost
  ro: SMC-PAD merge și când proiectorul lui e stins: când un clip pe alt perete a stins celelalte lămpi (sau lampa lui e stinsă cât se folosește alt perete), apăsările ajung la peretele activ în loc să se piardă
- en: While YouTube, Plex, HBO Max, Netflix, Disney+ or Prime Video plays a video on the wall the remote is on, the other walls of the room switch their lamps off after 5 seconds (quieter, darker, kinder to the projectors). They stay off while the video is paused or the next one is chosen; hold Up, go Home or move the remote to light them again
  ro: Cât timp YouTube, Plex, HBO Max, Netflix, Disney+ sau Prime Video rulează un video pe peretele pe care e telecomanda, ceilalți pereți din cameră își sting lampa după 5 secunde (mai liniște, mai întuneric, mai blând cu proiectoarele). Rămân stinși cât video-ul e pe pauză sau se alege următorul; ține apăsat Sus, apasă Acasă sau mută telecomanda ca să-i aprinzi din nou
- en: YouTube and other apps get more of the projector: behind them Polyorama does less (the Kinect counts people at its standby pace, the tilt keystone stops redoing its maths), about a fifth of a processor core freed on a projector with a Kinect
  ro: YouTube și celelalte aplicații primesc mai mult din proiector: în spatele lor Polyorama face mai puțin (Kinectul numără oamenii în ritmul de veghe, keystone-ul după înclinare nu-și mai reface calculele), cam o cincime dintr-un nucleu eliberată pe un proiector cu Kinect
- en: The SMC-PAD's Rec no longer opens VMS-1 while YouTube, Plex or another app is in front; from the menu it still does
  ro: Rec de pe SMC-PAD nu mai deschide VMS-1 cât timp YouTube, Plex sau altă aplicație e în față; din meniu o face în continuare
- en: Phone app, Apps: the same page as on the web. "Add app" sits at the top, apps still on their way to this projector say why they wait (with "Install now"), each app is on "Every projector" or "Only" one of them, and adding shows the apps' own icons
  ro: Aplicația de telefon, Aplicații: aceeași pagină ca pe web. „Adaugă aplicație” e sus, aplicațiile care încă vin spre acest proiector spun de ce așteaptă (cu „Instalează acum”), fiecare aplicație e pe „Toate proiectoarele” sau „Doar” pe unul dintre ele, iar la adăugare apar iconițele aplicațiilor
- en: Picture corners by hand (web and phone): the projector follows the drag much faster: each step goes straight to that projector and is drawn as soon as it lands
  ro: Colțurile imaginii de mână (web și telefon): proiectorul urmează tragerea mult mai repede: fiecare pas merge direct la acel proiector și e desenat imediat ce ajunge
- en: Aligning a projector by hand while an app (YouTube) plays on it brings the alignment grid in front; the app comes back when you finish
  ro: Alinierea de mână a unui proiector pe care rulează o aplicație (YouTube) aduce grila de aliniere în față; aplicația revine când termini
- en: The SMC-PAD in YouTube, Plex or HBO Max: the arrow pads, OK and Back move around the app as in the menu, Play plays the video and Pause pauses it (pressed again, it plays on). In the menu Play is still OK and Pause still mutes
  ro: SMC-PAD în YouTube, Plex sau HBO Max: pad-urile săgeți, OK și Înapoi navighează prin aplicație ca în meniu, Play pornește clipul, iar Pauza îl oprește (apăsată din nou, îl pornește). În meniu Play rămâne OK, iar Pauza oprește sunetul
- en: ChromaDepth's Kelp forest redrawn like a blacklight poster: long wavy blades on gas bladders streaming in the current, fish with tails, fins and a black stripe, jellyfish with a ribbed bell and trailing tentacles, glowing plankton at every depth and a blue reef far away, every shape a solid colour with a black outline
  ro: Pădurea de alge din ChromaDepth redesenată ca un poster sub lumină neagră: frunze lungi și ondulate pe vezicule, purtate de curent, pești cu coadă, aripioare și o dungă neagră, meduze cu clopot nervurat și tentacule lungi, plancton luminos la orice adâncime și un recif albastru în depărtare, fiecare formă o culoare plină cu contur negru
- en: ChromaDepth: a new Kelp forest, and the scene opens on it. You drift slowly through tall kelp at night with fish schools and jellyfish: red stalks near you, yellow further, a few green, blue far behind, every shape outlined in black so the glasses give the depth. Nothing comes closer than 6 m and everything moves slowly
  ro: ChromaDepth: o pădure de alge nouă, iar scena pornește cu ea. Plutești încet noaptea printre alge înalte, cu bancuri de pești și meduze: tulpinile roșii aproape, galbene mai departe, câteva verzi, albastre departe în spate, fiecare formă conturată cu negru ca ochelarii să dea adâncimea. Nimic nu vine mai aproape de 6 m și totul se mișcă încet
- en: Prism is now called ChromaDepth, and it and Anaglyph have their own icons: a prism splitting a beam of light, and a pair of 3D glasses. In both scenes Up and Down switch to the next or previous shape
  ro: Prisma se numește acum ChromaDepth, iar ea și Anaglif au iconițe proprii: o prismă care desface o rază de lumină și o pereche de ochelari 3D. În ambele scene Sus și Jos trec la forma următoare sau anterioară
- en: ChromaDepth calibration: the Green on a blue background page is gone
  ro: Calibrarea ChromaDepth: pagina Verde pe fundal albastru nu mai există
- en: The SMC-PAD's help lists the knobs in one column, 8 at the top to 1 at the bottom, on the wall and the web
  ro: Ajutorul SMC-PAD arată potențiometrele pe o coloană, de la 8 sus la 1 jos, pe perete și pe web
- en: An SMC-PAD that stays connected but whose presses stop arriving (after the app updates with the pad on) is opened again by itself within a few seconds of the next press
  ro: Un SMC-PAD care rămâne conectat dar ale cărui apăsări nu mai ajung (după o actualizare a aplicației cu padul pornit) e redeschis singur în câteva secunde de la următoarea apăsare
- en: The SMC-PAD in the menu: Play is OK and Pause mutes the sound (they used to play or stop what an app was playing); knobs 2 and 3 no longer move the selection, the pads do that
  ro: SMC-PAD în meniu: Play e OK, iar Pauza oprește sunetul (înainte porneau sau opreau ce reda o aplicație); potențiometrele 2 și 3 nu mai mută selecția, pad-urile fac asta
- en: The SMC-PAD's buttons light up in VMS-1 and the Experimental synth: Play stays green while the beat plays, Rec red while recording, < and > lit since they change the mode, and a button glows while held. A lesson pointing at a button blinks it. In the menu the buttons look as before (dim white); nothing is saved on the pad, so switching it off and on brings back its own lights
  ro: Butoanele SMC-PAD se aprind în VMS-1 și în sintetizatorul experimental: Play rămâne verde cât merge ritmul, Rec roșu cât înregistrează, < și > aprinse fiindcă schimbă modul, iar un buton ținut apăsat luminează. O lecție care arată un buton îl face să clipească. În meniu butoanele arată ca înainte (alb slab); nimic nu se salvează pe pad, așa că oprirea și pornirea lui îi aduce înapoi luminile proprii
- en: An SMC-PAD whose Bluetooth link drops for a moment keeps playing: it used to come back with its lights working but every press lost until it was switched off and on
  ro: Un SMC-PAD a cărui legătură Bluetooth cade o clipă continuă să cânte: înainte revenea cu luminile mergând, dar fiecare apăsare se pierdea până la oprire și repornire
- en: The SMC-PAD greets you: when it is switched on and its lights come up, a rainbow runs across its pads (as when Pad Live opens), then they show what they do
  ro: SMC-PAD te salută: când e pornit și luminile lui se aprind, un curcubeu trece peste pad-uri (ca la deschiderea Pad Live), apoi arată ce face fiecare
- en: Pad Live: hold < on the pad to leave (Stop is the pad's Pause and now only lights up); Back on the remote still leaves
  ro: Pad Live: ține < pe pad ca să ieși (Stop e Pauza padului și acum doar se aprinde); Înapoi de pe telecomandă iese în continuare
- en: The SMC-PAD's every message is known: pads still play after SHIFT + OCTAVE or TRANSPOSE (they move all 16 pads to other notes), the knobs work in KNOB BANK 2 without jumping, and pressing harder on a held pad (aftertouch) fills it on Pad Live and the web instead of counting as unknown
  ro: Fiecare mesaj al SMC-PAD e cunoscut: pad-urile cântă și după SHIFT + OCTAVE sau TRANSPOSE (care mută toate cele 16 pad-uri pe alte note), potențiometrele merg în KNOB BANK 2 fără salturi, iar apăsarea mai tare pe un pad ținut (aftertouch) îl umple în Pad Live și pe web în loc să fie numărată necunoscută
- en: The SMC-PAD's help is easier to find: the pad lesson now shows it (press < and > together), and after a minute and a half on the menu, VMS-1 or the synth without opening it, a tip says so once. On VMS-1's Drums the top two rows say what they do ("Mute kick"), and the lessons' hints say the buttons are right of the pads
  ro: Ajutorul SMC-PAD se găsește mai ușor: lecția padului îl arată acum (apasă < și > împreună), iar după un minut și jumătate în meniu, în VMS-1 sau în sintetizator fără să-l fi deschis, un sfat spune asta o dată. La Tobe în VMS-1 primele două rânduri spun ce fac („Amuțește toba mare”), iar indiciile lecțiilor spun că butoanele sunt în dreapta padurilor
- en: The SMC-PAD has a help: press < and > together and the wall shows what every pad, knob and button does right there (the menu, VMS-1's current mode, the Experimental synth), laid out as the pad is; the pads keep working while it shows, pad 16 (or OK held on the remote) starts that place's lesson, and < and > again, Back or 20 s without a touch close it. Pad Live, the web's live view and How to play pages say so
  ro: SMC-PAD are acum un ajutor: apasă < și > împreună și peretele arată ce face fiecare pad, potențiometru și buton chiar acolo (meniul, modul curent din VMS-1, sintetizatorul experimental), așezate ca pe pad; pad-urile merg în continuare cât timp e afișat, pad-ul 16 (sau OK ținut pe telecomandă) pornește lecția locului, iar < și > din nou, Înapoi sau 20 s fără nicio atingere îl închid. Pad Live, vederea live de pe web și paginile Cum se cântă spun asta
- en: The SMC-PAD's lights come back by themselves after the pad reconnects (they stayed off until the projector restarted), and a pad that goes quiet is left alone for a moment instead of being asked for its whole setup at once
  ro: Luminile SMC-PAD revin singure după ce padul se reconectează (rămâneau stinse până la repornirea proiectorului), iar un pad care tace e lăsat în pace o clipă în loc să i se ceară imediat toată configurația
- en: The web app loads faster and sends much less: only the open page is loaded, in your language, the walls stream only what the page shows, and a wall that is switched off reads "off" calmly instead of errors and the whole app going offline
  ro: Aplicația web se încarcă mai repede și trimite mult mai puțin: se încarcă doar pagina deschisă, în limba ta, pereții trimit doar ce arată pagina, iar un perete oprit apare liniștit „oprit” în loc de erori și de toată aplicația trecută offline
- en: VMS-1 is heard from the wall the SMC-PAD (or a keyboard) is connected to, when that wall's speaker is as good as the others': the pads sound at once, without a trip over Wi-Fi first. A HY300 Pro+ no longer counts as having a HY450's speaker, so it isn't picked to play the sound late
  ro: VMS-1 se aude din peretele la care e conectat SMC-PAD-ul (sau o claviatură), dacă difuzorul lui e la fel de bun ca al celorlalți: pad-urile sună imediat, fără să treacă întâi prin Wi-Fi. Un HY300 Pro+ nu mai e socotit cu difuzor de HY450, așa că nu mai e ales să dea sunetul cu întârziere
- en: A pad hit in VMS-1 no longer waits while the wall redraws the pad's strip, its lights or the session it sends to the other walls, and the strip shows the hit sooner
  ro: O lovitură de pad în VMS-1 nu mai așteaptă cât timp peretele redesenează banda pad-ului, luminile lui sau sesiunea pe care o trimite celorlalți pereți, iar banda arată lovitura mai repede
- en: A lesson stays where it belongs: opening VMS-1 in the middle of the menu's lesson puts that lesson aside (VMS-1's own lesson is offered instead), and it picks up again back in the menu. Its pad words and demos no longer show up inside VMS-1, and a demo plays itself only once per step
  ro: O lecție rămâne la locul ei: dacă deschizi VMS-1 în mijlocul lecției meniului, lecția aceea e pusă deoparte (în locul ei e oferită lecția VMS-1) și continuă când revii în meniu. Textele pentru pad și demonstrațiile ei nu mai apar în VMS-1, iar o demonstrație se face singură doar o dată la fiecare pas
- en: An SMC-PAD that ran flat works again once it is back on: it used to come back as connected while every press went nowhere (and its lights stayed unavailable) until the projector restarted
  ro: Un SMC-PAD care a rămas fără baterie merge din nou după ce revine: înainte apărea conectat, dar nicio apăsare nu ajungea nicăieri (iar luminile rămâneau indisponibile) până la repornirea proiectorului
- en: Pad Live, the web's live view and the lessons' little picture now look like the SMC-PAD itself: its dark case, the eight knobs on the left numbered as printed (1 and 2 at the bottom, with RATE, SWING, TEMPO and LATCH under them), the 16 large pads in the middle (on the web with their printed words), and the column of ten buttons on the right, with BT, KNOB BANK and NOTE REPEAT added
  ro: Pad Live, vederea live de pe web și desenul mic din lecții arată acum ca SMC-PAD însuși: carcasa lui închisă la culoare, cele opt potențiometre în stânga numerotate ca pe pad (1 și 2 jos, cu RATE, SWING, TEMPO și LATCH sub ele), cele 16 pad-uri mari la mijloc (pe web cu textele tipărite pe ele) și coloana de zece butoane în dreapta, cu BT, KNOB BANK și NOTE REPEAT adăugate
- en: Lessons speak DualShock: with a DualShock they say ✕, ○, PS and R1 where the remote's say OK, Back, Home and the wall picker, in VMS-1's lessons too
  ro: Lecțiile vorbesc limba DualShock: cu un DualShock spun ✕, ○, PS și R1 acolo unde ale telecomenzii spun OK, Înapoi, Acasă și alegerea peretelui, și în lecțiile VMS-1
- en: Pad lights on or off for each projector (Settings, Connections, and on the web in the SMC-PAD's sheet): off, the pad keeps its own colours and Polyorama stops talking to its lights; Pad Live and the web's live view say "off in Settings"
  ro: Luminile padului pornite sau oprite pentru fiecare proiector (Setări, Conexiuni, și pe web în fișa SMC-PAD): oprite, padul își păstrează culorile lui și Polyorama nu mai vorbește cu luminile lui; Pad Live și vederea live de pe web spun „stinse din Setări”
- en: The SMC-PAD's quick menu and its notes (hold to turn the walls off, no favourite yet) show on the wall the pad commands, where its keys go, not on the projector it is connected to
  ro: Meniul rapid al SMC-PAD și mesajele lui (ține ca să stingi pereții, încă niciun favorit) apar pe peretele pe care padul îl comandă, unde merg tastele lui, nu pe proiectorul la care e conectat
- en: The SMC-PAD as a remote now reaches an app in front of the wall it commands, like that projector's own remote: the arrows, OK, Back and Play go into YouTube or Plex (Back on every wall, the rest on rooted walls), Home still brings Polyorama back
  ro: SMC-PAD ca telecomandă ajunge acum și la o aplicație deschisă pe peretele pe care îl comandă, ca telecomanda acelui proiector: săgețile, OK, Înapoi și Play merg în YouTube sau Plex (Înapoi pe orice perete, restul pe pereții cu root), iar Acasă aduce înapoi Polyorama
- en: Lessons that teach by doing. The first time a remote, a DualShock or the SMC-PAD reaches the menu, or the pad reaches VMS-1, the wall offers a short lesson (OK takes it; on an instrument hold Stop); one line at a time, the next only once you did it, with a ring on what to press and the pads to hit glowing on the pad itself. Five lessons: Menu basics, The pad as a remote, VMS-1: your first beat, VMS-1: jamming and Experimental synth: first song; hold Back (or Stop) to put one away, it picks up where it was. Now and then a tip shows something not found yet. Start or replay them in Settings, System, Lessons on the wall, with "Start the lesson on the wall" on the web's new How to play pages (Library, from VMS-1 and the synth, with the pad's map for every mode), or with ? on the phone's VMS-1. Tips (System) turns offers and tips off for a wall, Exhibit for the whole room
  ro: Lecții în care înveți făcând. Prima dată când o telecomandă, un DualShock sau SMC-PAD ajunge la meniu, sau padul ajunge la VMS-1, peretele oferă o lecție scurtă (OK o pornește; la un instrument ține Stop); câte un rând, următorul abia după ce l-ai făcut, cu un cerc pe ce trebuie apăsat și cu pad-urile de lovit aprinse chiar pe pad. Cinci lecții: Meniul, pe scurt, Padul ca telecomandă, VMS-1: primul tău ritm, VMS-1: jam și Sintetizatorul experimental: primul cântec; ține Înapoi (sau Stop) ca s-o lași deoparte, apoi continuă de unde a rămas. Din când în când un sfat arată ceva încă negăsit. Le pornești sau le reiei din Setări, Sistem, Lecții pe perete, cu „Pornește lecția pe perete” din noile pagini Cum se cântă de pe web (Bibliotecă, de la VMS-1 și sintetizator, cu harta padului pentru fiecare mod) sau cu ? în VMS-1 pe telefon. Sfaturi (Sistem) oprește ofertele și sfaturile pe un perete, Expoziție pe toată camera
- en: The SMC-PAD plays VMS-1 like a Push or an MPC: < and > step through Drums (the eight voices, hit harder to play louder; the top rows switch voices off and flash with their hits), Drum steps (the voice's 16 steps: hit, accent, off), Bass keys (two octaves of the bass; hold two pads to slide), Bass steps (note, accent, slide, off; hold a step and turn knob 1 for its pitch) and Session (the drum and bass patterns: a tap starts one on the next bar, an empty one gets a copy first). Bank B picks the voice, the octave and the patterns. Each knob shows its handle on the wall as it turns (the drums' Tune, Decay, Tone, Level, tempo and swing; the bass's filter and sound) and is recorded with Rec while the beat runs. Play, Stop (again: undo, held: redo) and Rec (held: clear the voice or the bass line). The wall shows the pad's map on a mode change, then a strip at the foot of the picture with the pads as they are lit
  ro: SMC-PAD cântă la VMS-1 ca un Push sau un MPC: < și > trec prin Tobe (cele opt voci, lovești mai tare și sună mai tare; rândurile de sus opresc sau pornesc vocile și clipesc la loviturile lor), Pași de tobe (cei 16 pași ai vocii: lovitură, accent, nimic), Clape de bas (două octave de bas; ține două pad-uri ca să aluneci), Pași de bas (notă, accent, legato, nimic; ține un pas și rotește primul potențiometru pentru înălțime) și Sesiune (ritmurile de tobe și de bas: o atingere pornește unul la măsura următoare, unul gol primește întâi o copie). Banca B alege vocea, octava și ritmurile. Fiecare potențiometru își arată reglajul pe perete când se rotește (la tobe Acord, Cădere, Timbru, Nivel, tempo și swing; la bas filtrul și sunetul) și se înregistrează cu Rec cât timp merge ritmul. Play, Stop (din nou: anulează, ținut: reface) și Rec (ținut: șterge vocea sau linia de bas). La schimbarea modului peretele arată harta padului, apoi o bandă la baza imaginii cu pad-urile cum sunt aprinse
- en: The SMC-PAD's pads light up in Polyorama's colours, over Bluetooth or USB: each pad wears what it does (the remote's keys, the synth's and VMS-1's pads), dim when it is just there and bright while it plays or is held; Pad Live opens with a rainbow across the pads, then lights the pad you hit. Pad Live and the web's live view say whether the lights are off, connecting, on or unavailable and why. The pad's own colours come back when nothing uses it, and its saved setup is never changed
  ro: Pad-urile SMC-PAD se aprind în culorile Polyorama, prin Bluetooth sau USB: fiecare pad poartă ce face (tastele telecomenzii, pad-urile sintetizatorului și ale VMS-1), slab când doar e acolo și tare cât cântă sau e ținut; Pad Live începe cu un curcubeu peste pad-uri, apoi aprinde pad-ul lovit. Pad Live și vederea live de pe web spun dacă luminile sunt stinse, se conectează, aprinse sau indisponibile și de ce. Culorile proprii ale padului revin când nimic nu-l folosește, iar configurația salvată în el nu se schimbă niciodată
- en: VMS-1 keeps eight patterns per machine. On the wall they are the small squares under Drums and Bass (move the remote left of Play: OK plays one from the next bar, hold OK empties it); on the phone they are the numbered squares over the pads (touch to play, hold to empty). An empty one first gets a copy of the pattern playing, so you carry on from there. Swing (50-75 %) is a handle beside Tempo on the drums' pattern. The phone has Undo and Redo for the last 32 changes to patterns and sounds. Pads and keys play as hard as they are struck, drums down to ghost notes, the bass between plain and accented. The session is saved on the walls and the phone and comes back after a restart
  ro: VMS-1 ține opt ritmuri pentru fiecare instrument. Pe perete sunt pătrățelele de sub Tobe și Bas (du telecomanda la stânga lui Play: OK pornește unul de la măsura următoare, ține OK ca să-l golești); pe telefon sunt pătratele numerotate de deasupra pad-urilor (atinge ca să pornești, ține apăsat ca să golești). Unul gol primește întâi o copie a ritmului care se aude, ca să continui de acolo. Swing (50-75 %) e un reglaj lângă Tempo, la ritmul tobelor. Telefonul are Anulează și Refă pentru ultimele 32 de schimbări ale ritmurilor și sunetelor. Pad-urile și clapele cântă cât de tare sunt lovite: tobele până la note fantomă, basul între normal și accentuat. Sesiunea se salvează pe pereți și pe telefon și revine după o repornire
- en: The SMC-PAD plays the Experimental synth like a Push: < and > step through Drums (the kit, hit harder to play louder), Keys (C minor on the selected part; bank B moves the octave and picks the part), Session (parts by patterns: a tap starts a pattern on the next bar, an empty one gets a copy first) and Mix (select, mute, solo). The knobs shape the part you play (cutoff, resonance, envelope, motion, drive, delay, reverb; bank B the rest), Play, Rec and Stop run the music, Stop again undoes and a long Stop redoes. On a mode change the wall shows the pad's map for two seconds, then a small chip that names each knob as it turns. Controls you taught the synth keep their job
  ro: SMC-PAD cântă la sintetizatorul experimental ca un Push: < și > trec prin Tobe (setul, lovești mai tare și sună mai tare), Clape (Do minor pe partea aleasă; banca B schimbă octava și alege partea), Sesiune (părți pe modele: o atingere pornește un model la măsura următoare, unul gol primește întâi o copie) și Mixaj (alege, amuțește, solo). Potențiometrele modelează partea pe care o cânți (filtru, rezonanță, anvelopă, mișcare, distorsiune, ecou, reverb; banca B restul), Play, Rec și Stop conduc muzica, Stop din nou anulează, iar Stop ținut reface. La schimbarea modului peretele arată harta padului două secunde, apoi o etichetă mică ce numește fiecare potențiometru când se rotește. Comenzile învățate de sintetizator își păstrează rolul
- en: The SMC-PAD is a remote for the room when no instrument is open: the pads are Home, the arrows and OK, Menu, Back, the quick menu, Mute, Identify, walls off (hold) and four favourites (VMS-1, the Experimental synth and the room's first two starred items); knob 1 is the room's volume, knobs 2 and 3 scroll, Play and Stop control what plays, Rec opens VMS-1 and < > move the remote to the next wall. Pad Live shows what each pad does. Turn it off with "Pad as a remote" in Connections
  ro: SMC-PAD e telecomanda camerei când nu e deschis niciun instrument: pad-urile sunt Acasă, săgețile și OK, Meniu, Înapoi, meniul rapid, Fără sunet, Identifică, stinge pereții (ține apăsat) și patru favorite (VMS-1, sintetizatorul experimental și primele două marcate cu steluță); primul potențiometru e volumul camerei, al doilea și al treilea derulează, Play și Stop controlează ce se aude, Rec deschide VMS-1, iar < > mută telecomanda pe peretele vecin. Pad Live arată ce face fiecare pad. Se oprește din „Pad ca telecomandă” în Conexiuni
- en: The web and the phone see a MIDI pad live too. In Settings › Connections, a MIDI device's button opens its live view: the pad drawn as on the wall's Pad Live, every hit, turn and press as it happens, the checklist and the last messages; Show on the wall opens Pad Live on its projector. Its sheet has Use as remote. On the phone, a MIDI device shows what it sends and has Show on the wall
  ro: Webul și telefonul văd și ele un pad MIDI în timp real. În Setări › Conexiuni, butonul unui dispozitiv MIDI deschide vederea live: padul desenat ca în Pad Live de pe perete, fiecare lovitură, rotire și apăsare pe loc, lista de încercări și ultimele mesaje; Arată pe perete deschide Pad Live pe proiectorul lui. Fișa lui are Folosește ca telecomandă. Pe telefon, un dispozitiv MIDI arată ce trimite și are Arată pe perete
- en: Pad Live: a MIDI pad or keyboard on the wall, live, like Controller Live. Every pad, knob and button lights where it sits (pads fill with how hard they are hit, knobs show their turn), the pads play drums, and a checklist counts what was tried ("14 of 29 tested") beside the last messages, the unknown ones in red. Open it with Test on the device (wall, web, phone) or the quick menu's Controller when no game controller is on; hold Stop on the pad or Back to leave. Pads and keys also answer faster
  ro: Pad Live: un pad sau o claviatură MIDI pe perete, în timp real, ca Controller Live. Fiecare pad, potențiometru și buton se aprinde unde e (pad-urile se umplu după cât de tare sunt lovite, potențiometrele își arată poziția), pad-urile cântă tobe, iar o listă numără ce a fost încercat („14 din 29 încercate”) lângă ultimele mesaje, cele necunoscute cu roșu. Se deschide cu Test pe dispozitiv (perete, web, telefon) sau cu Controller din meniul rapid când nu e pornit niciun controller de joc; ține Stop pe pad sau Înapoi ca să ieși. Pad-urile și clapele răspund și mai repede
- en: Prism: City at night is a tram ride down a busy avenue at eye level: cars, vans and buses in three lanes each way, people walking the pavements (some on the phone, some with a bag), lit shops with people inside, awnings and neon signs, trees, street lamps, traffic lights and the tram's wires overhead, towers rising behind. Each flat's windows light up and go dark on their own. Everything is coloured by how far it is: passing cars red, people and shops yellow, the city ahead green to blue. Canyon flight is gone
  ro: Prismă: Orașul noaptea e o călătorie cu tramvaiul pe un bulevard aglomerat, la nivelul ochilor: mașini, dube și autobuze pe trei benzi în fiecare sens, oameni pe trotuare (unii la telefon, unii cu o geantă), magazine luminate cu oameni înăuntru, copertine și reclame cu neon, copaci, felinare, semafoare și firele tramvaiului deasupra, turnuri în spate. Ferestrele fiecărui apartament se aprind și se sting singure. Totul e colorat după cât de departe e: mașinile care trec roșii, oamenii și magazinele galbene, orașul din față verde până la albastru. Zborul prin canion a fost scos
- en: Scenes for ChromaDepth glasses (Prism, the ChromaDepth calibration): the settings strip that OK opens has no white text, which the glasses double; its words are red, so the strip floats in front of the scene
  ro: Scenele pentru ochelari ChromaDepth (Prismă, calibrarea ChromaDepth): banda de setări pe care o deschide OK nu mai are text alb, pe care ochelarii îl dublează; cuvintele sunt roșii, așa că banda plutește în fața scenei
- en: Focus (web, Adjust picture): coarse « » buttons beside − + move the lens ten steps at a time, and a held button lights up. Auto focus keeps going while the picture gets sharper, however far out of focus it starts, shows its progress with a Stop button, and says what the last run did. The projector's own refocus after moving is under More
  ro: Focalizare (web, Ajustează imaginea): butoanele « » de lângă − + mută lentila câte zece pași, iar butonul ținut apăsat se aprinde. Focalizarea automată continuă cât timp imaginea devine mai clară, oricât de neclară ar fi la început, arată cât a progresat, are un buton Oprește și spune ce a făcut ultima dată. Refocalizarea proprie a proiectorului după mutare e la Mai mult

## 2026-12-03
- en: SMC-PAD: all 16 pads play VMS-1's drums (the black-key pads were silent), in both pad banks; in the Experimental synth the pad follows the selected part instead of being stuck on the drums. A USB MIDI keyboard or pad now works all the time, in VMS-1 too, not only while the Experimental synth is open
  ro: SMC-PAD: toate cele 16 pad-uri cântă tobele din VMS-1 (pad-urile de pe clapele negre tăceau), în ambele bănci; în sintetizatorul experimental pad-ul urmează partea aleasă în loc să rămână blocat pe tobe. O claviatură sau un pad MIDI pe USB merge acum tot timpul, și în VMS-1, nu doar cât e deschis sintetizatorul experimental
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
