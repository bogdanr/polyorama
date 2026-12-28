# Polyorama changelog
The main things each update brings, newest first. One section per date (UTC, the date in the
version name: `2026.11.06-g69f521ff`). Every user-visible change gets one short line in English
and in Romanian:

    - en: What changed, in a few words
      ro: Ce s-a schimbat, în câteva cuvinte

`tools/release/publish_update.py` puts the lines newer than the channel's previous release into
the update (the wall shows them when it asks, the web UI under System); the GitHub release uses
the same text. Fixes nobody would notice don't need a line.

## 2026-12-28
- en: The button on a dark projector turns on only that projector; Power on the remote still switches the whole room
  ro: Butonul de pe un proiector stins îl aprinde doar pe el; Power de pe telecomandă comută în continuare toată camera
- en: The home's AI account is connected by scanning a code on the wall or with one button on the web page: log in at OpenRouter and approve, no key to copy
  ro: Contul AI al casei se conectează scanând un cod de pe perete sau cu un buton în pagina web: intri în OpenRouter și aprobi, fără nicio cheie de copiat
- en: A projector on the floor or ceiling stays lit while you set its corners, and Back on another projector no longer takes the grid away
  ro: Un proiector pe podea sau pe tavan rămâne aprins cât îi pui colțurile, iar Înapoi pe alt proiector nu mai ascunde grila
- en: A projector that was off when the assistant's key was set gets it from the others when it comes back; the Studio picks a good model by itself when none was chosen
  ro: Un proiector care era oprit când s-a pus cheia asistentului o primește de la celelalte când revine; Studioul alege singur un model bun când nu ai ales tu unul
- en: A home without fono can use its OpenRouter account: the entity answers and the lessons are read aloud; talking to it needs credit in the account
  ro: O casă fără fono își poate folosi contul OpenRouter: entitatea răspunde și lecțiile sunt citite cu voce; ca să te audă, contul are nevoie de credit
- en: Learn: encouragements, the times tables and small sums are spoken in every home, in English or Romanian, without fono
  ro: Învățăm: încurajările, tabla înmulțirii și adunările mici se aud în orice casă, în română sau engleză, fără fono
- en: The Bluetooth remote's two focus buttons open Learn and the gallery on a projector that has no focus motor
  ro: Cele două butoane de focalizare ale telecomenzii Bluetooth deschid Învață și galeria pe un proiector fără motor de focalizare
- en: Learn: sums, times tables, the number line and word problems are in English too, in a home that is not in Romanian
  ro: Învățăm: adunările, tabla înmulțirii, axa numerelor și problemele sunt și în engleză, în casele care nu sunt în română
- en: Lessons for the Romanian national exam (Evaluarea Națională 2027), maths, subjects I and II: a child in the 8th grade gets a starting test, then practises what they don't know, from the exam's level up; the parent's page shows the points so far. In Romanian or English, as the projector is set
  ro: Lecții pentru Evaluarea Națională 2027, matematică, Subiectele I și II: copilul de clasa a VIII-a primește un test inițial, apoi exersează ce nu știe, de la nivelul examenului în sus; pagina părintelui arată punctele de până acum. În română sau în engleză, după limba proiectorului
- en: Lessons: one switch on a child's page sends the lesson answers, without the name, so we can improve the lessons; it is off until a parent turns it on, and turning it off deletes them
  ro: Lecții: un comutator pe pagina copilului trimite răspunsurile, fără nume, ca să îmbunătățim lecțiile; e oprit până îl pornește părintele, iar oprirea le șterge
- en: The other lessons and typing stay in Romanian: with another language set, the typing card shows only once a child is added
  ro: Celelalte lecții și „Tastez” rămân în română: cu altă limbă setată, cardul „Tastez” apare doar după ce adaugi un copil
- en: Pairing: the projector shows only the code, big and in its colour, and it has 4 digits instead of 6. After five wrong codes pairing waits a minute
  ro: Asociere: proiectorul arată doar codul, mare și în culoarea lui, cu 4 cifre în loc de 6. După cinci coduri greșite, asocierea așteaptă un minut
- en: Sport and the basketball coach have their own voices, in the language of the home, also without fono
  ro: Sportul și antrenorul de baschet au vocile lor, în limba casei, și fără fono
- en: Wi-Fi without the remote: a projector with no network shows a code, a phone's camera opens the page to pick the network, no app needed. It comes by itself in a new home too
  ro: Wi-Fi fără telecomandă: un proiector fără rețea arată un cod, camera telefonului deschide pagina unde alegi rețeaua, fără aplicație. Apare singur și într-o casă nouă
- en: Phone app: every phone you pair can also change settings, there is no switch for it any more. A phone paired before without settings pairs once more, and the projector now shows its code
  ro: Aplicația de telefon: orice telefon asociat poate schimba și setările, nu mai există comutator. Un telefon asociat înainte fără setări se asociază încă o dată, iar proiectorul îi arată acum codul
- en: The alignment grid no longer stays on a projector that starts without Wi-Fi, and Back closes it
  ro: Grila de aliniere nu mai rămâne pe un proiector pornit fără Wi-Fi, iar Înapoi o închide
- en: Speaker test: each speaker says its name in every home, in English or Romanian, without fono
  ro: Testul boxelor: fiecare boxă își spune numele în orice casă, în română sau engleză, fără fono
- en: The picture straightens itself while you aim a projector, and never shifts by itself at rest.
  ro: Imaginea se îndreaptă singură cât timp potrivești proiectorul și nu se mai mișcă singură în repaus.
- en: The phone moves the picture's corners on its whole screen: slow for fine, two fingers for the whole picture; the edge of the light holds a corner.
  ro: Telefonul mută colțurile imaginii pe tot ecranul: încet pentru finețe, două degete pentru toată imaginea; marginea luminii oprește colțul.
- en: Adjust picture saves every change at once, with Undo and Back to how it was; no more alignment sessions.
  ro: Ajustează imaginea salvează imediat fiecare schimbare, cu Anulează și Înapoi cum era; fără sesiuni de aliniere.
- en: A corner dragged slightly past the edge no longer turns the correction off in YouTube and other apps.
  ro: Un colț tras puțin peste margine nu mai oprește corecția în YouTube și alte aplicații.

## 2026-12-27
- en: Phone app: in a home with several rooms, tap the room's name on Home to change the room. It no longer drifts to another room or home when a projector stops answering
  ro: Aplicația de telefon: într-o casă cu mai multe camere, atinge numele camerei din Acasă ca să schimbi camera. Nu mai trece singură în altă cameră sau altă casă când un proiector nu răspunde
- en: Keystone by hand follows your finger again after keystone was switched off once, on the phone and on the web page
  ro: Keystone de mână urmează din nou degetul după ce a fost oprit o dată, de pe telefon și din pagina web
- en: Phone app: tap a projector while pairing and it shows its code by itself
  ro: Aplicația de telefon: la asociere, atinge un proiector și codul apare singur pe perete
- en: Sound through a USB sound card no longer crackles while a video plays, on a rooted projector
  ro: Sunetul printr-o placă de sunet USB nu mai pocnește în timpul unui video, pe un proiector cu root

## 2026-12-26
- en: Heavy films in Plex and other video apps drop far fewer frames on a rooted projector: downloading no longer pushes the picture aside
  ro: Filmele grele din Plex și alte aplicații video pierd mult mai puține cadre pe un proiector cu root: descărcarea nu mai dă imaginea la o parte

## 2026-12-25
- en: Usage statistics: Polyorama tells its makers which scenes and apps are used, for how long, and what is connected, never names, 18+ content, lesson results or headband readings. Settings > System > Maintenance shows exactly what is sent, turns it off for the whole home and deletes it
  ro: Statistici de utilizare: Polyorama le spune creatorilor ce scene și aplicații sunt folosite, cât timp și ce este conectat, niciodată nume, conținut 18+, rezultate la lecții sau date de la bandă. Setări > Sistem > Întreținere arată exact ce se trimite, le oprește pentru toată casa și le șterge
- en: Basketball coach, a new game in Play for a projector with a Kinect: a coach on the wall trains you with a real basketball. He shows eight short drills (each hand, low and high or crossover, driving the ball or keeping it from a defender, between the legs in slow steps, the pivot or a stop with it, eyes up, jumping to a bell), counts only what he asked for and says at once what was wrong. Then you choose one more, play a short match and get a card that races your own records. Two players can be a team, and the court grows from a school yard to an arena
  ro: Antrenorul de baschet, un joc nou la Joacă pentru un proiector cu Kinect: un antrenor pe perete te antrenează cu o minge de baschet adevărată. Îți arată opt exerciții scurte (fiecare mână, jos și sus sau schimbarea mâinii, condusul mingii sau apărarea ei, printre picioare pas cu pas, pivotul sau oprirea cu pivot, ochii sus, săritura la clopot), numără doar ce a cerut și îți spune pe loc ce n-a fost bine. Apoi alegi încă unul, joci un meci scurt și primești un card care se întrece cu recordurile tale. Doi jucători pot fi o echipă, iar terenul crește de la curtea școlii la arenă
- en: The sly duck, a new game in Play for a projector with a Kinect: throw a real tennis ball at the duck on the wall. It sits, then hides under the water, then flies past; quick hits multiply the points, and it flees from whoever comes too near
  ro: Rața șmecheră, un joc nou la Joacă pentru un proiector cu Kinect: arunci o minge de tenis adevărată în rața de pe perete. Întâi stă, apoi se ascunde sub apă, apoi zboară; loviturile rapide înmulțesc punctele, iar de cine vine prea aproape fuge
- en: Muse is one app now: the exercises sit on the page they belong to (Eyes and Face on Face, Breath and Breath hold on Heart, Mind reader on Mind) and come back to it. The head keeps its eyes on you, sees your raised eyebrows and stands in the middle of Overview; Waves shows in amber the mains hum that is filtered out of your signal
  ro: Muse e acum o singură aplicație: exercițiile stau pe pagina de care țin (Ochi și Față la Față, Respirația și Ținutul respirației la Inimă, Cititorul de gânduri la Minte) și se întorc la ea. Capul te privește în ochi, îți vede sprâncenele ridicate și stă în mijlocul paginii principale; la Unde vezi cu portocaliu zgomotul de la priză scos din semnalul tău
- en: Muse: a new, realistic head drawn in a few pen strokes, the same on every page. It turns with you, blinks, looks aside, raises its brows, clenches its jaw, and a dot on its band beats with your heart
  ro: Muse: un cap nou, realist, desenat din câteva linii, același pe toate paginile. Se întoarce odată cu tine, clipește, privește în lateral, ridică sprâncenele, încleștează maxilarul, iar un punct de pe bandă bate odată cu inima ta
- en: Muse: a new Electric page shows the electric field around you, felt by the headband: turn your head and its lines turn, come near a charger and they crowd in. Muse Live names what spoils the signal and says when it got better. The Muse lab is now a page of Muse, on one card
  ro: Muse: o pagină nouă, Electric, arată câmpul electric din jurul tău, simțit de bandă: întorci capul și liniile se întorc, te apropii de un încărcător și se îndesesc. Muse Live spune ce strică semnalul și când s-a îmbunătățit. Laboratorul Muse e acum o pagină din Muse, pe un singur card
- en: Muse lab: it says when mains hum (a laptop on its charger, a cable) drowns the ear sensors. The eyes-closed part takes 15 seconds instead of 30, with soft notes on the way and a louder bell at the end
  ro: Laboratorul Muse: îți spune când zgomotul de la priză (un laptop la încărcat, un cablu) acoperă senzorii de la urechi. Partea cu ochii închiși ține 15 secunde în loc de 30, cu note blânde pe parcurs și un clopoțel mai tare la final
- en: Muse: the wall and the phone say when the band is on upside down, and the lab no longer starts a recording by itself that way. In the phone app, Muse lab and Unwind ask who wears the band: pick a name, add one, choose the part and press OK from the phone. One OK on the remote is enough again
  ro: Muse: peretele și telefonul îți spun când banda e pusă cu susul în jos, iar laboratorul nu mai pornește singur o înregistrare așa. În aplicația de telefon, laboratorul Muse și Unwind întreabă cine poartă banda: alegi un nume, adaugi unul, alegi partea și apeși OK de pe telefon. De pe telecomandă ajunge din nou un singur OK
- en: Polyorama Setup, which prepares a new projector from one USB stick, comes with every release, in English and Romanian
  ro: Polyorama Setup, care pregătește un proiector nou de pe un singur stick USB, vine cu fiecare versiune, în engleză și română
- en: With a USB sound card (5.1 speakers), the volume starts at 30% at most when the projector starts and when Plex, YouTube or another video app opens; holding volume up stops at 80%, press again to go higher
  ro: Cu o placă de sunet USB (boxe 5.1), volumul pornește de la cel mult 30% la pornirea proiectorului și când se deschide Plex, YouTube sau altă aplicație video; ținut apăsat, volumul se oprește la 80%, apasă din nou ca să urci mai mult

## 2026-12-24
- en: The Muse screens listen to the remote alone again: in a room with several projectors, OK used to open the same screen over and over. "Who is wearing the band?" shows a code to scan to add your name
  ro: Ecranele Muse ascultă din nou doar ele de telecomandă: într-o cameră cu mai multe proiectoare, OK deschidea iar și iar același ecran. „Cine poartă banda?” arată un cod de scanat ca să-ți adaugi numele
- en: Muse: blinks, raised eyebrows, looks left and right and slow breathing are found much better, and mains hum no longer reads as a poor contact. In the Muse lab the mind reader now says its guess first, then asks if it was right
  ro: Muse: clipitul, sprâncenele ridicate, privirile la stânga și la dreapta și respirația lentă sunt recunoscute mult mai bine, iar brumul de la rețea nu mai apare drept contact slab. În laboratorul Muse, cititorul de gânduri spune întâi ce crede, apoi te întreabă dacă a ghicit
- en: More of the maker's software is kept out: the hidden app that turns some of these projectors into other people's internet exit is removed if it is there, and its servers, the ad service's and the casting app's second one are blocked. On the HY350 Max and HY450 the hidden root access and a maintenance console open to the whole network are now closed too
  ro: Mai mult din softul producătorului rămâne afară: aplicația ascunsă care face din unele proiectoare ieșirea la internet a altora e scoasă dacă există, iar serverele ei, ale serviciului de reclame și al doilea server al aplicației de casting sunt blocate. Pe HY350 Max și HY450 sunt închise acum și accesul root ascuns și o consolă de service deschisă întregii rețele
- en: HY300HIFI: the lamp really goes off, with Power and after the set time; before, the picture stayed lit
  ro: HY300HIFI: lampa se stinge cu adevărat, din Power și după timpul ales; înainte imaginea rămânea aprinsă
- en: The lamp goes off by itself after the set time even when another home's projector nearby keeps asking to be joined
  ro: Lampa se stinge singură după timpul ales și când un proiector din altă casă, aflat în aceeași rețea, tot cere să fie asociat
- en: Varmints: 17 new creatures that really walk, turn, climb, hop and fly, from a gecko and a tree frog to a crow, a scorpion and a hornet. Lead one with a gamepad's stick or a mouse; with a Kinect they freeze when you walk by, flee from your hand and come out when you sit still. A very quiet sound, which can be turned off
  ro: Gâzănii: 17 vietăți noi care chiar merg, se întorc, se cațără, sar și zboară, de la gecko și brotăcel la cioară, scorpion și viespe. Conduci una cu maneta sau cu mouse-ul; cu un Kinect îngheață când treci pe lângă ele, fug de mâna ta și ies când stai liniștit. Un sunet foarte discret, care se poate opri
- en: Varmints do more with a gamepad or a mouse: L1 and R1 (or the wheel) take another creature, R2 (or a click) has it do its trick, L2 (or the button held) calls the others, who come running and gather round it. The mouse now works with a gamepad connected too
  ro: Gâzăniile fac mai multe cu maneta sau cu mouse-ul: L1 și R1 (sau rotița) trec la altă vietate, R2 (sau un clic) o pune să-și facă numărul, L2 (sau butonul ținut apăsat) le cheamă pe celelalte, care vin în fugă și se strâng în jurul ei. Mouse-ul merge acum și cu o manetă conectată
- en: Sampler and VMS-1: a new projector gets six ready sound kits and six songs by itself, instead of empty pads
  ro: Sampler și VMS-1: un proiector nou primește singur șase seturi de sunete și șase melodii gata făcute, în loc de paduri goale
- en: More to discover, at the end of Apps: what your projector can do with a Kinect, a Muse headband or your own photos, and what comes back for Halloween or in winter. The first Kinect or headband says on the wall what it added to the menu
  ro: Mai multe de descoperit, la capătul rândului Aplicații: ce poate face proiectorul cu un Kinect, cu o bandă Muse sau cu pozele tale și ce revine de Halloween sau iarna. Primul Kinect sau prima bandă spune pe perete ce a adus în meniu
- en: A code to scan with the phone opens the projector's web page, at the end of the first start and in System
  ro: Un cod de scanat cu telefonul deschide pagina web a proiectorului, la sfârșitul primei porniri și în Sistem
- en: A mouse or a keyboard with a touchpad works on the projector it is plugged into: point at an item in the menu and click it, paint with light with the button held, turn an artefact in Archaeology by dragging it and zoom with the wheel. The right button does nothing
  ro: Un mouse sau o tastatură cu touchpad merge pe proiectorul la care e conectat: arăți un element din meniu și dai clic pe el, pictezi cu lumină ținând butonul apăsat, iar în Arheologie rotești obiectul trăgând de el și apropii cu rotița. Butonul drept nu face nimic
- en: Light painting with a keyboard: Ctrl+S saves, and Enter clears the wall only when held for 3 seconds
  ro: Pictură cu lumină de la tastatură: Ctrl+S salvează, iar Enter șterge peretele doar dacă îl ții 3 secunde
- en: The menu shows only what your home can use: no Kinect or headband items if you never had one, no family photos or Constellation without a photo server, no entity without fono. What you own but isn't plugged in stays, dimmed
  ro: Meniul arată doar ce se poate folosi la tine acasă: fără jocuri de Kinect sau de bentiță dacă nu ai avut niciodată una, fără pozele familiei sau Constelația fără server de poze, fără entitate fără fono. Ce ai, dar nu e conectat, rămâne, estompat
- en: Ghosts and Cemetery come for Halloween, October 15 to November 5. The winter globe stays from December to the end of February, without Santa and the strings of lights after January 7
  ro: Fantomele și Cimitirul vin de Halloween, 15 octombrie - 5 noiembrie. Globul de iarnă stă din decembrie până la sfârșitul lui februarie, după 7 ianuarie fără Moș Crăciun și fără ghirlande
- en: Learn: a new projector has all the lessons from the start, and Learn shows a big code to scan with the phone, to add a child
  ro: Învățăm: un proiector nou are toate lecțiile de la început, iar Învățăm arată un cod mare de scanat cu telefonul, ca să adaugi un copil
- en: Learn: time spent in Typing no longer uses up the day's lessons, and choosing a child with the remote no longer opens Typing instead
  ro: Învățăm: timpul de la Tastez nu mai consumă lecțiile zilei, iar alegerea copilului din telecomandă nu mai deschide Tastez în loc de lecție
- en: Web page, Library, Art: the light paintings come first and show right on their card, each with its picture, date and ✕. A painting deleted by mistake can be brought back for 7 days
  ro: Pagina web, Bibliotecă, Artă: picturile cu lumină sunt primele și se văd direct pe cardul lor, fiecare cu imagine, dată și ✕. O pictură ștearsă din greșeală se poate recupera timp de 7 zile
- en: Light painting: a painting saved on one projector no longer hides those saved on another
  ro: Pictura cu lumină: o pictură salvată la un proiector nu le mai ascunde pe cele salvate la altul
- en: A new projector asks for the language and the Wi-Fi the first time it starts, all with the remote. The Wi-Fi password has its own keyboard on the wall: hold OK for a capital, and a wrong password can be mended instead of typed again
  ro: Un proiector nou întreabă de limbă și de Wi-Fi la prima pornire, totul din telecomandă. Parola de Wi-Fi are tastatura ei pe perete: ții OK pentru majusculă, iar o parolă greșită se corectează, nu se scrie din nou
- en: A projector on its own no longer lists what needs a Kinect or a headband it doesn't have
  ro: Un proiector singur nu mai arată în meniu ce cere un Kinect sau o bentiță pe care nu le are
- en: The start picture also shows on the HY300 Pro models that still had the maker's logo
  ro: Imaginea de pornire apare și pe modelele HY300 Pro care aveau încă sigla producătorului
- en: On newer HY300 Pro models the lamp comes back on as it should, the projector no longer restarts after it, and the picture and mirror settings work
  ro: Pe modelele HY300 Pro mai noi lampa se aprinde la loc cum trebuie, proiectorul nu mai repornește după aceea, iar setările de imagine și de oglindire funcționează
- en: Winter globe: the tree and the strings of lights stay lit when you come back to the scene after another one
  ro: Globul de iarnă: bradul și ghirlandele rămân aprinse și când revii la scenă după alta
- en: Light painting: a colour over white shows again. Colours still mix into white where they cross, and the next colour covers it. The clear's countdown comes up only after both hands have stayed up for 3 seconds, no longer while somebody paints high on the wall
  ro: Pictură cu lumină: o culoare pusă peste alb se vede din nou. Culorile se amestecă în continuare până la alb, iar următoarea culoare îl acoperă. Numărătoarea pentru ștergere apare doar după ce ambele mâini stau sus 3 secunde, nu și când pictează cineva sus pe perete
- en: Power held a little too long no longer shuts the projector down: up to three seconds it switches the lamp, longer turns the projector off
  ro: Dacă ții Power puțin prea mult, proiectorul nu se mai oprește: până la trei secunde stinge sau aprinde lampa, mai mult îl oprește de tot
- en: Windows on a projector alone in its room: up and down go camera by camera, each in its own window and with its name
  ro: Ferestre pe un proiector singur în cameră: sus și jos trec de la o cameră la alta, fiecare în fereastra ei și cu numele ei
- en: On a new projector the winter globe no longer stays without its globe for hours: what a scene needs is fetched as soon as there is Wi-Fi
  ro: Pe un proiector nou globul de iarnă nu mai rămâne ore întregi fără glob: ce-i trebuie unei scene se descarcă imediat ce are Wi-Fi

## 2026-12-23
- en: Winter globe: with a subwoofer in the room the fireworks are felt, not only heard; the music stays as loud as it was, and the room's volume turns both
  ro: Globul de iarnă: cu un subwoofer în cameră, artificiile se simt, nu doar se aud; muzica rămâne la fel de tare, iar volumul camerei le dă pe amândouă mai încet sau mai tare
- en: VMS-1: the starting songs stand on the first page of Songs. The phone keeps only the kits its songs play
  ro: VMS-1: melodiile de început stau pe prima pagină din Songs. Telefonul păstrează doar kiturile pe care le cântă melodiile lui
- en: VMS-1: the ready-made kits are now short, dry sounds: drums, a note, the song's four chords, a woman's word each; the echo is a knob, Space (knob 6 of the sampler, and in the phone's mixer). Kits and recordings that no song plays no longer pile up. The sand behind you no longer misses hits in fast rhythms
  ro: VMS-1: kiturile gata făcute au acum sunete scurte și curate: tobe, o notă, cele patru acorduri ale melodiei, câte un cuvânt spus de o femeie; ecoul e un buton, Spațiu (butonul 6 al samplerului și în mixerul de pe telefon). Kiturile și înregistrările pe care nu le cântă nicio melodie nu se mai adună. Nisipul din spate nu mai pierde lovituri în ritmurile rapide
- en: Time machine: in every age somebody comes to you out of the distance, stops, looks at you, does something and goes on: a mammoth with its calf, an aurochs bull, a pharaoh's barge, a dragon that breathes fire, a biplane that loops the loop, a robot gardener that waves; and the giant of the dinosaurs is now seen, on the very steps you hear. New sounds for each, new things to learn about them, and the false thump under the old tunes is gone
  ro: Mașina timpului: în fiecare epocă vine cineva din depărtare până la voi, se oprește, vă privește, face ceva și pleacă mai departe: un mamut cu puiul lui, un bour, barca faraonului, un dragon care scuipă foc, un avion care face lupinguri, un robot grădinar care vă face cu mâna; iar uriașul dinozaurilor se vede acum, chiar pe pașii pe care îi auziți. Sunete noi pentru fiecare, lucruri noi de aflat despre ei, iar bubuitul fals de sub melodiile vechi a dispărut
- en: Sport: the remote stays on Sport's wall, the exercise you pick comes first, every screen says in words what to do, and a small picture shows how the Kinect sees you; walk under an exercise and jump to start with it; push-ups and rows are counted right, and no more than one exercise a day goes to the max
  ro: Sport: telecomanda rămâne pe peretele cu Sport, exercițiul ales e primul, fiecare ecran spune în cuvinte ce ai de făcut, iar o imagine mică arată cum te vede Kinectul; mergi sub un exercițiu și sari ca să începi cu el; flotările și ramatul sunt numărate corect, iar pe zi un singur exercițiu merge la maxim
- en: VMS-1: the women's voices of the starting songs stand in front of the music, in every drop, with new whispered words; the phone takes over sounds remade on the walls and no longer lists a song twice
  ro: VMS-1: vocile de femeie din melodiile de început stau în fața muzicii, în fiecare drop, cu vorbe noi șoptite; telefonul preia sunetele refăcute pe pereți și nu mai arată o melodie de două ori
- en: The remote: a press no longer counts twice on a wall that had been started in two ways; a window opened and shut again at once
  ro: Telecomanda: o apăsare nu mai contează de două ori pe un perete pornit în două feluri; fereastra se deschidea și se închidea la loc imediat
- en: Windows: when a camera's picture drops, the window keeps the last one, then mists over, then turns to night, and clears when the camera is back; no more black glass and "no signal". Cameras are played with a few seconds in hand, so short hiccups do not show
  ro: Ferestre: când o cameră se întrerupe, fereastra păstrează ultima imagine, apoi se aburește, apoi se lasă noaptea, și se limpezește când revine camera; gata cu geamul negru și „fără semnal”. Camerele rulează cu câteva secunde de rezervă, așa că sughițurile scurte nu se văd
- en: VMS-1: the sampler has a beat of its own. PAD BANK turns the pads into the sixteen steps of the sound you played last; hold a step and turn a knob for its loudness, pitch, a roll, the bars it is heard in and its length. Eight patterns, in Session beside the drums and the bass, and in the songs
  ro: VMS-1: samplerul are ritmul lui. PAD BANK face din paduri cei șaisprezece pași ai sunetului cântat ultimul; ții un pas și rotești un buton pentru tărie, înălțime, tremolo, măsurile în care se aude și lungime. Opt ritmuri, în Session lângă tobe și bas, și în melodii
- en: VMS-1: the mixer has all three machines and shows the room with its loudspeakers, whose cones move; the sand behind you is thrown by every sound and runs to that sound's figure; the bass's octave pads are violet
  ro: VMS-1: mixerul are toate cele trei mașini și arată camera cu boxele ei, ale căror membrane se mișcă; nisipul din spate e aruncat de fiecare sunet și se așază în figura lui; padurile de octavă ale basului sunt violet
- en: VMS-1: knob 4 changes the sampler's sounds while you play. Turn it and the wall shows each kit's creatures; stop, and the kit joins in on the next bar. The ready-made kits stay as they are: what you change goes into your own copy
  ro: VMS-1: butonul 4 schimbă sunetele samplerului în timp ce cânți. Îl rotești și peretele arată creaturile fiecărui set; te oprești, iar setul intră la măsura următoare. Seturile gata făcute rămân cum sunt: ce schimbi se pune în copia ta
- en: VMS-1: the sand behind you now answers in the instant of the hit: every sound sends a wave across the wall in its machine's colour and the grains fly, fall and gather again. The mixer shows you from above among the loudspeakers, with a subwoofer that moves with the lowest sounds. On the tape machine, < or > takes you back to the sounds or the steps
  ro: VMS-1: nisipul din spate răspunde acum chiar în clipa loviturii: fiecare sunet trimite un val peste perete, în culoarea mașinii lui, iar boabele zboară, cad și se adună la loc. Mixerul te arată de sus, între boxe, cu un subwoofer care se mișcă la sunetele cele mai joase. La magnetofon, < sau > te duce înapoi la sunete sau la pași
- en: VMS-1 on the phone is a whole control surface: Songs, Parts, Drums, Bass, Sampler and Mixer, each one touch away. Start a song or a part of it, move several faders at once, put each machine where it should sound in the room, wind and cut the sampler's tape with a finger. It joins the walls by itself when VMS-1 plays there, and the walls' songs and sounds are copied to the phone to play anywhere
  ro: VMS-1 pe telefon e acum o suprafață de control întreagă: Melodii, Părți, Drums, Bass, Sampler și Mixer, fiecare la o atingere. Pornești o melodie sau o parte din ea, miști mai multe fadere deodată, pui fiecare mașină unde vrei să se audă în cameră, derulezi și tai banda samplerului cu degetul. Se leagă singur de pereți când VMS-1 cântă acolo, iar melodiile și sunetele de pe pereți se copiază pe telefon, ca să cânți oriunde
- en: Time machine: the Mechanism and Subwoofer settings are gone; the laboratory always gives its whole tour, and a subwoofer is found by itself
  ro: Mașina timpului: setările Mecanism și Subwoofer au dispărut; laboratorul face mereu turul întreg, iar subwooferul e găsit singur
- en: VMS-1: the six starting songs are new music, and so are their kits: women's voices that sing words, a robot in love, guitar, strings, whole hooks. Each song has eight parts that grow out of each other, from intro to the big drop, and any part follows any other in tune, for the bass now goes along with the song's chords. The drums have more body, and a new knob, Pump, lets everything breathe with the kick
  ro: VMS-1: cele șase melodii de pornire sunt muzică nouă, cu seturi noi: voci de femeie care cântă cuvinte, un robot îndrăgostit, chitară, viori, refrene întregi. Fiecare are opt părți care cresc una din alta, de la intro la marele drop, și orice parte se leagă de oricare alta, fiindcă basul merge acum după acordurile melodiei. Tobele au mai mult corp, iar un buton nou, Pompă, face totul să respire cu toba mare
- en: VMS-1: start from zero by holding Rec for three seconds, or with the button in the phone and web song lists. A new empty song joins on the next bar while the beat runs on; the old one is kept, and Stop brings it back. Change a pattern of a locked song and it goes on as your own copy
  ro: VMS-1: începi de la zero ținând Rec trei secunde, sau cu butonul din lista de melodii de pe telefon și din web. O melodie nouă, goală, intră la măsura următoare, iar tactul merge mai departe; cea veche e păstrată, iar Stop o aduce înapoi. Dacă schimbi un ritm dintr-o melodie blocată, continui pe copia ta

## 2026-12-22
- en: Your phone's whole screen on any projector with Smart View (or any other wireless-display menu). The projectors show up in the phone's list only while someone looks for one, and nothing needs pressing on the wall. A Samsung phone's volume buttons turn the room's volume
  ro: Tot ecranul telefonului pe orice proiector, cu Smart View (sau alt meniu de proiectare fără fir). Proiectoarele apar în lista telefonului doar cât le caută cineva și nu trebuie apăsat nimic la perete. Butoanele de volum ale unui telefon Samsung schimbă volumul camerei
- en: A projector no longer restarts its Wi-Fi by mistake after three minutes with another app in front
  ro: Un proiector nu își mai repornește din greșeală Wi-Fi-ul după trei minute cu altă aplicație în față
- en: The artefacts take two thirds of the room they took on the projector, with the same picture, and the recorded voices about a seventh
  ro: Obiectele de arheologie ocupă pe proiector două treimi din cât ocupau, cu aceeași imagine, iar vocile înregistrate cam o șeptime
- en: Time machine: people and animals stop now and then, look around, graze, and set off again; nobody glides by at one speed any more
  ro: Mașina timpului: oamenii și animalele se mai opresc, se uită în jur, pasc și pornesc iar; nimeni nu mai alunecă la viteză constantă
- en: Time machine: among the dinosaurs nobody explains anything any more: something huge walks round the room, a whisper asks for silence, and with a Kinect it hears whoever speaks.
  ro: Mașina timpului: la dinozauri nu mai explică nimeni nimic: ceva uriaș ocolește camera, o șoaptă cere liniște, iar cu un Kinect îl aude pe cel care vorbește.
- en: Sport: a new card under Play, on the wall with the Kinect. A stick man shows the exercise and moves with you; the wall counts, sees from your speed how many you have left, and plans the next session, with your own dumbbells, barbell, vest and bands (write them on the web page). Each adult and child has their own history
  ro: Sport: un card nou la Joacă, pe peretele cu Kinect. Un omuleț îți arată exercițiul și se mișcă odată cu tine; peretele numără, vede după viteză câte mai poți și plănuiește ședința următoare, cu ganterele, haltera, vesta și elasticele tale (le scrii în pagina web). Fiecare adult și copil are istoricul lui
- en: Children: you can type a child's height on their profile, and a wall no longer saves somebody else's height as theirs
  ro: Copii: poți scrie înălțimea copilului în profilul lui, iar peretele nu mai salvează înălțimea altcuiva drept a lui
- en: Windows: the whole room goes to a place at once (under water, the Pacific, a mountain cabin, a harbour at night), each with its own sound. By itself it goes where it looks good at that hour; Up and Down on the remote change the place, OK opens the windows
  ro: Ferestre: toată camera merge odată într-un loc (sub apă, Pacific, cabană la munte, port seara), fiecare cu sunetul lui. Singură merge unde arată bine la ora aceea; Sus și Jos de pe telecomandă schimbă locul, OK deschide ferestrele
- en: Windows, Home: the cameras you put on each wall, and only those; the yard at its full sharpness
  ro: Ferestre, Acasă: camerele puse de voi pe fiecare perete și numai ele; curtea, la toată claritatea ei
- en: Windows: the frames look like real aluminium windows, lit by the room and by what is outside, with the handle where a real one is; OK opens only the active wall's window, and the sound comes from one wall, the one with the room's speakers
  ro: Ferestre: ramele arată ca niște ferestre adevărate de aluminiu, luminate de cameră și de ce e afară, cu mânerul la locul lui; OK deschide doar fereastra de pe peretele activ, iar sunetul vine de pe un singur perete, cel cu boxele camerei
- en: Windows: a camera that is black or off air gives way to another one by itself, and windows move smoother
  ro: Ferestre: o cameră neagră sau căzută e înlocuită singură cu alta, iar ferestrele se mișcă mai fluid
- en: VMS-1 and the instruments answer at once: a pad is heard in the room's speakers 10 ms after it is hit (was over 110), and the crackle while playing is gone (a USB sound card on a HY450)
  ro: VMS-1 și instrumentele răspund pe loc: un pad se aude în boxele camerei la 10 ms după ce îl lovești (erau peste 110), iar pârâitul din timpul cântatului a dispărut (placă de sunet USB pe un HY450)

## 2026-12-21
- en: VMS-1 in a room of several walls: the front shows what the pads hold, the left how the sound is made and shaped, the right a mixing desk, and the walls behind sand that the sound arranges
  ro: VMS-1 într-o cameră cu mai mulți pereți: în față ce țin padurile, în stânga cum se naște și se modelează sunetul, în dreapta un mixer, iar pe pereții din spate nisip aranjat de sunet
- en: Sampler: a new app in the menu, and a machine of VMS-1. Sixteen pads, each sound a creature; hold an empty pad to record the room (a wall's Kinect, or the phone's microphone), Rec + pad records over
  ro: Sampler: o aplicație nouă în meniu și o mașină a lui VMS-1. Șaisprezece pad-uri, fiecare sunet o creatură; ține un pad gol ca să înregistrezi camera (Kinect-ul unui perete sau microfonul telefonului), Rec + pad înregistrează peste
- en: Sampler, tape machine: PAD BANK on the SMC-PAD puts the last pad's sound on a tape machine. Knobs cut it (3 4 marks, 5 6 finely), wind the tape (7) and set its speed (2); hold Rec to record on it; the numbers on the wall say which knob and pad
  ro: Sampler, magnetofon: PAD BANK pe SMC-PAD pune sunetul ultimului pad pe un magnetofon. Knob-urile îl taie (3 4 semnele, 5 6 fin), derulează banda (7) și îi dau viteza (2); ține Rec ca să înregistrezi pe el; numerele de pe perete spun ce knob și ce pad
- en: Sampler: several kits on a wall (Up past the top row and Down past the bottom row change the kit)
  ro: Sampler: mai multe kituri pe un perete (Sus peste rândul de sus și Jos sub rândul de jos schimbă kitul)
- en: On the SMC-PAD, knob 1 is the volume everywhere, in both knob banks: the room's in the menus and in VMS-1's Session and Songs, the instrument's own in Drums, Bass and the synth; the other knobs moved up to make room
  ro: Pe SMC-PAD, knobul 1 e volumul peste tot, în ambele bănci de knoburi: al camerei în meniuri și în Session și Songs din VMS-1, al instrumentului în Tobe, Bas și sintetizator; celelalte knoburi s-au mutat ca să-i facă loc
- en: VMS-1's instructions (< and > together on the pad) are new: the three buttons and what each answers, then the pad as it lies with what every knob and pad does, white on black; they stay until closed, a pad you hold lights up on them and a knob you turn says its value. Nothing covers the picture by itself any more: a new mode or PAD BANK is said in the strip
  ro: Instrucțiunile VMS-1 (< și > împreună pe pad) sunt noi: cele trei butoane și la ce răspunde fiecare, apoi padul cum stă, cu ce face fiecare knob și pad, alb pe negru; rămân până le închizi, padul pe care îl ții se aprinde pe ele, iar knobul pe care îl rotești își spune valoarea. Nimic nu mai acoperă singur desenul: un mod nou sau PAD BANK se spune în banda de jos
- en: In Romanian, VMS-1's sounds and modes keep the names every instrument prints (Kick, Snare, Decay, Cutoff; Drums, Bass, Session, Songs)
  ro: În română, sunetele și modurile din VMS-1 păstrează numele de pe orice instrument (Kick, Snare, Decay, Cutoff; Drums, Bass, Session, Songs)
- en: VMS-1's Mix: where an instrument sounds and how wide are set right in the drawing of the room, and said in words (front, front right, behind) instead of degrees
  ro: Mix-ul din VMS-1: unde se aude un instrument și cât de larg se reglează direct în desenul camerei, spuse în cuvinte (față, față-dreapta, spate) în loc de grade
- en: VMS-1's drum Decay ends at 1 s
  ro: Decay-ul tobelor din VMS-1 se oprește la 1 s

## 2026-12-20
- en: VMS-1 on the SMC-PAD: the 16 steps start at the bottom-left pad and end top right; a step is soft, plain or hard by how hard the pad is struck, shown by the pad's light and the block's size; the step being played is white; the steps are lit on a pad moved by OCTAVE too
  ro: VMS-1 pe SMC-PAD: cei 16 pași încep de la padul din stânga jos și se termină sus în dreapta; un pas e încet, normal sau tare după cât de tare lovești padul, arătat de lumina padului și de mărimea blocului; pasul care cântă e alb; pașii se aprind și pe un pad mutat cu OCTAVE
- en: VMS-1's bass envelope keeps its shape and handles in place when a note is shorter than the shape (a step of the pattern), and Attack goes up to 1 s
  ro: Anvelopa basului din VMS-1 își păstrează forma și mânerele la locul lor când nota e mai scurtă decât forma (un pas din ritm), iar Attack merge până la 1 s
- en: The SMC-PAD's Play, Pause and Rec light up again with an instrument, on the DAW preset too, as on a hardware transport: Play while it plays, Pause while it stands still, Rec while it records (blinking while armed and stopped)
  ro: Play, Pause și Rec de pe SMC-PAD se aprind din nou cu un instrument, și pe presetul DAW, ca la un transport hardware: Play cât cântă, Pause cât stă, Rec cât înregistrează (clipește cât e armat și oprit)
- en: VMS-1 on the SMC-PAD is laid out anew: < and > choose what the pads are (Drums, Bass, Session, Songs), PAD BANK switches between playing and writing the 16 steps, KNOB BANK turns the knobs to their second page. One press writes a step, as hard as it is struck; held, K1 and K2 change that step
  ro: VMS-1 pe SMC-PAD are o așezare nouă: < și > aleg ce sunt padurile (Tobe, Bas, Sesiune, Melodii), PAD BANK schimbă între cântat și scrisul celor 16 pași, KNOB BANK trece knob-urile pe a doua pagină. O apăsare scrie un pas, cât de tare e lovit; ținut apăsat, K1 și K2 schimbă acel pas
- en: VMS-1 keeps songs: 32 places in the pad's Songs mode (a tap plays a song from the next bar at its own tempo, an empty pad takes a copy, Rec with an empty pad a new empty song), and a list on the web (Library › VMS-1 › Songs) and on the phone (♫) to name, lock, download or bin them
  ro: VMS-1 ține melodii: 32 de locuri în modul Melodii al padului (o atingere cântă melodia de la măsura următoare, cu tempoul ei, un pad liber ia o copie, Rec cu un pad liber o melodie nouă, goală), plus o listă pe web (Bibliotecă › VMS-1 › Melodii) și pe telefon (♫) ca să le numești, blochezi, descarci sau arunci
- en: VMS-1's Session is a mixer: each instrument has a volume knob (left: softer, right: the others softer), a tap on the pattern that plays silences the instrument, and with room speakers each instrument has its place in the room (Where, How wide), drawn from above
  ro: Sesiunea din VMS-1 e un mixer: fiecare instrument are un knob de volum (stânga: mai încet, dreapta: celelalte mai încet), o atingere pe ritmul care cântă oprește instrumentul, iar cu boxele camerei fiecare instrument are locul lui în cameră (Unde, Cât de larg), desenat de sus
- en: VMS-1 shows which knob of the pad turns each handle, as a numbered ring beside it (white: the first knob bank, orange: after KNOB BANK), and a bass note pressed harder opens the filter
  ro: VMS-1 arată ce knob al padului mișcă fiecare mâner, cu un inel numerotat lângă el (alb: prima bancă de knob-uri, portocaliu: după KNOB BANK), iar o notă de bas apăsată mai tare deschide filtrul
- en: VMS-1's lessons teach the pad's new layout, and the pad's help names both knob banks
  ro: Lecțiile VMS-1 predau noua așezare a padului, iar ajutorul padului numește ambele bănci de knob-uri
- en: The SMC-PAD plays the same on its DAW preset (SHIFT + pad 2): Play, Stop, Rec, < > and the knobs used to do nothing there, so VMS-1 took the pads only
  ro: SMC-PAD cântă la fel și pe presetul lui DAW (SHIFT + pad 2): Play, Stop, Rec, < > și knob-urile nu făceau nimic acolo, așa că VMS-1 primea doar padurile
- en: The SMC-PAD's KNOB BANK works in VMS-1 and the Experimental synth: it turns the knobs to their second page, whatever bank the pads are in (in VMS-1's bass: Attack, Decay, Sustain and Release on knobs 1-4), and the wall says "knobs: bank 2" in orange. PAD BANK no longer moves the knobs
  ro: KNOB BANK de pe SMC-PAD merge în VMS-1 și în sintetizatorul experimental: trece knob-urile pe a doua pagină, indiferent de banca padurilor (la basul din VMS-1: Attack, Decay, Sustain și Release pe knob-urile 1-4), iar peretele scrie „knob-uri: banca 2” cu portocaliu. PAD BANK nu mai mută knob-urile
- en: The wall shows the SMC-PAD's PAD BANK half a second after the button is pressed, before a pad is played, and a pad moved by OCTAVE gets its bank B lights too
  ro: Peretele arată PAD BANK de pe SMC-PAD la jumătate de secundă după apăsare, înainte să fie lovit un pad, iar un pad mutat cu OCTAVE primește și luminile băncii B
- en: Typing: a guest who already types well is placed by the whole first minute (one slow key no longer keeps them on four keys), and no letter is held back for speed under 1.2 s
  ro: Tastez: un musafir care tastează deja bine e așezat după tot primul minut (o tastă lentă nu-l mai ține la patru taste), iar nicio literă nu mai e oprită pentru viteză sub 1,2 s
- en: Typing: a new key opens once the others are typed accurately, at a child's own pace (no longer at a text speed in the letters game)
  ro: Tastez: o tastă nouă se deschide când celelalte sunt scrise corect, în ritmul copilului (nu mai e cerută viteza de text în jocul cu litere)
- en: Room › Sound is new: the room from above, a tap makes a speaker say its name, Match finds which output drives which speaker, levels are set by ear, and every change applies at once
  ro: Cameră › Sunet este nou: camera văzută de sus, o atingere face boxa să-și spună numele, Potrivire află ce ieșire duce la ce boxă, nivelurile se potrivesc după ureche, iar orice schimbare se aplică pe loc
- en: Films and every other app (Plex, YouTube) play through the room's speakers on a rooted projector with the sound card: the right speakers, the crossover to the subwoofer and the levels from Room › Sound, surround as it is, with no added delay; Listen has a "Film sound" check
  ro: Filmele și orice altă aplicație (Plex, YouTube) se aud prin boxele camerei pe un proiector cu root și placă de sunet: boxele potrivite, frecvența de tăiere spre subwoofer și nivelurile din Cameră › Sunet, surround așa cum este, fără întârziere în plus; la Ascultă există o verificare „Sunet de film”
- en: With room speakers set up, the projector's own sounds play through them, on the right speakers and at the levels set in Room › Sound: games, lessons and instruments, the voice (from the centre) and a scene's sound (from its wall)
  ro: Cu boxele camerei configurate, sunetele proprii ale proiectorului se aud prin ele, pe boxele potrivite și la nivelurile din Cameră › Sunet: jocuri, lecții și instrumente, vocea (din centru) și sunetul unei scene (dinspre peretele ei)
- en: Room › Sound, Bass: a sweep finds where the front speakers fade (the crossover) and the notes that boom or rattle, which the subwoofer then plays softer; thunder is a close strike with a heavy low blast and a long roll, the heartbeat is deeper
  ro: Cameră › Sunet, Bas: un ton care alunecă arată unde slăbesc boxele din față (frecvența de tăiere) și notele care bubuie sau zdrăngăne, pe care subwooferul le redă apoi mai încet; tunetul este un trăsnet apropiat, cu o lovitură grea de bas și un bubuit lung, iar bătăile inimii sunt mai adânci
- en: A film no longer stalls for good when the USB sound card drops off its port for a moment: the wall starts its sound again by itself, and the card's volume buttons can no longer take the card down
  ro: Un film nu mai rămâne blocat când placa de sunet USB dispare o clipă de pe port: peretele își repornește singur sunetul, iar butoanele de volum ale plăcii nu o mai pot scoate din funcțiune
- en: The switch between low-latency sound and film sound no longer gets stuck halfway after a few changes
  ro: Trecerea între sunetul cu latență mică și cel pentru filme nu mai rămâne blocată la jumătate după câteva schimbări
- en: A film's sound no longer falls behind its picture after another app (VMS-1, the menu) was opened over it while paused
  ro: Sunetul unui film nu mai rămâne în urma imaginii după ce o altă aplicație (VMS-1, meniul) a fost deschisă peste el cât era pe pauză

## 2026-12-19
- en: During a film, the other projectors stay dark after an update or a restart, and the remote's volume no longer turns them on
  ro: În timpul unui film, celelalte proiectoare rămân stinse după o actualizare sau o repornire, iar volumul de pe telecomandă nu le mai aprinde
- en: After an update a projector goes back to its own screen, instead of showing an old app (such as Settings) left open behind it
  ro: După o actualizare, proiectorul revine la ecranul lui, în loc să arate o aplicație veche (de exemplu Setări) rămasă deschisă în spate
- en: A film on one projector now also turns off the ceiling and floor projectors, not only the walls
  ro: Un film pe un proiector stinge acum și proiectoarele de pe tavan și podea, nu doar pereții
- en: Multiplication table: the voice waits as long as each child needs (their own speed, harder facts get more time), and "quick" is set in whole seconds by age
  ro: Tabla înmulțirii: vocea așteaptă cât are nevoie fiecare copil (viteza lui, mai mult timp la înmulțirile grele), iar „repede” e în secunde întregi, după vârstă
- en: Snow Globe: the Christmas tree and the string lights no longer stay dark after the room's layout changes
  ro: Glob de zăpadă: bradul și ghirlandele nu mai rămân stinse după ce se schimbă așezarea camerei
- en: Multiplication tables on the Kinect: the voice waits for the walk to the card, so an answer by heart earns its point
  ro: Tabla înmulțirii cu Kinect: vocea așteaptă drumul până la cartonaș, așa că un răspuns știut pe de rost primește punctul
- en: Time machine: the future is the year 2150, a good hundred years on; its people wear real colours, show their eyes and stand in warm lantern light; everyone in every age walks at a natural pace; fluffy clouds; tree trunks no longer have a see-through patch; the Middle Ages have no fireworks and no pterosaur, and a proper hay wagon; no brightness or sound setting (always full brightness, the room's volume sets the sound); on a long journey between two far times the years fly at first and slow down near our own time
  ro: Mașina timpului: viitorul este anul 2150, la o sută și ceva de ani de azi; oamenii lui poartă culori adevărate, li se văd ochii și stau în lumina caldă a felinarelor; în toate epocile oamenii merg în ritm firesc; nori pufoși; trunchiurile copacilor nu mai au o porțiune prin care se vede; în Evul Mediu nu mai sunt artificii și nici pterozaur, iar căruța cu fân arată a căruță; fără setări de luminozitate și sunet (mereu luminozitate maximă, volumul camerei dă sunetul); într-o călătorie lungă între două epoci îndepărtate anii trec repede la început și încetinesc aproape de zilele noastre

## 2026-12-18
- en: Lessons, times tables: counting by the number is shown only when a fact is met; after a miss the wall says the fact itself ("7 times 8 makes 56"); a few seconds after a question the voice says the answer, and a fact counts as known only when the child answers first; a table answered by counting (slower the further the count) is not passed yet
  ro: Lecții, tabla înmulțirii: numărarea din 3 în 3 apare doar când copilul întâlnește un fapt nou; după o greșeală se spune faptul („7 ori 8 fac 56”); după câteva secunde vocea spune răspunsul, iar un fapt e știut doar când copilul răspunde înaintea ei; o tablă spusă numărând (tot mai încet cu cât numără mai departe) nu e încă trecută

## 2026-12-17
- en: Films in Plex, YouTube and other video apps no longer crackle on a rooted projector: sound comes first, and Polyorama does less in the background while they play
  ro: Filmele din Plex, YouTube și alte aplicații video nu mai pârâie pe un proiector cu root: sunetul are prioritate, iar Polyorama lucrează mai puțin în fundal cât rulează
- en: Lessons, the number line: a child stays on a line until they know it (no jump from 0–100 to 0–1000 after a long day); the line starts with every mark numbered and the marks fade as the child places numbers precisely; a miss shows the way by place value (84: eight jumps of 10, then four steps)
  ro: Lecții, drumul: copilul rămâne pe un drum până îl știe (nu mai sare de la 0–100 la 0–1000 după o zi lungă); drumul începe cu toate semnele numerotate, iar ele dispar pe măsură ce copilul nimerește precis; o greșeală arată drumul pe zeci și unități (84: opt salturi de 10, apoi patru pași)
- en: Web Home: the room's lights, Identify and Calibrate are now at the top; the lights switch shows whether all are on, all off or how many are lit, and quick effects start open; with every lamp off it says the room is sleeping
  ro: Pagina Acasă din web: luminile camerei, Identifică și Calibrare sunt acum sus; comutatorul arată dacă toate sunt aprinse, toate stinse sau câte sunt aprinse, iar efectele rapide sunt deschise; cu toate lămpile stinse scrie că camera doarme
- en: Web Home: each projector's power button shows whether its lamp is on (lit in the projector's colour) or off
  ro: Pagina Acasă din web: butonul de pornire al fiecărui proiector arată dacă lampa e aprinsă (colorat în culoarea proiectorului) sau stinsă

## 2026-12-12
- en: Light painting for children: the brush lifts when a child's arm just rests out front, reaching for the colours no longer paints, only one person's three claps save, and a child the camera loses keeps their colour and brush
  ro: Pictura cu lumină pentru copii: pensula se ridică atunci când copilul doar ține brațul întins, drumul spre culori nu mai pictează, salvează doar trei bătăi din palme ale aceleiași persoane, iar un copil pierdut de cameră își păstrează culoarea și pensula
- en: Delete a painting saved by accident from the phone or the web app (Library > Art > Light paintings > Paintings); it is kept 7 days on the wall
  ro: Ștergi o pictură salvată din greșeală din telefon sau din aplicația web (Bibliotecă > Artă > Picturi cu lumină > Picturi); mai rămâne 7 zile pe perete
- en: Lessons: maths answers come on five cards instead of three, and "Which method?" shows all four methods, so guessing rarely scores; the other walls stay dark when a lesson is reopened
  ro: Lecții: la matematică răspunsurile au cinci cartonașe în loc de trei, iar „Care metodă?” arată toate cele patru metode, deci ghicitul rar nimerește; ceilalți pereți rămân stinși când lecția e redeschisă
- en: Typing has a new game, Agent T (opens at 8 keys): Shadow has taken the room, and real commands (ls, cat, ping, ssh, a password) free its walls one by one; the other walls show Shadow's screen, the ping and ACCESS GRANTED.
  ro: Tastez are un joc nou, Agentul T (se deschide la 8 taste): Umbra a preluat camera, iar comenzi adevărate (ls, cat, ping, ssh, o parolă) îi eliberează pereții unul câte unul; ceilalți pereți arată ecranul Umbrei, ping-ul și ACCES PERMIS.
- en: Windows: the window is now modern anthracite aluminium, and OK on the remote swings it open (the camera's sound comes in); aquaria are seen through a brass porthole; a monitor shows where the camera is, the time and the weather there instead of our clock, on a lighter label; two more aquarium cameras.
  ro: Ferestre: fereastra e acum din aluminiu antracit modern și se deschide cu OK de pe telecomandă (intră și sunetul camerei); acvariile se văd printr-un hublou de alamă; monitorul arată locul, ora și vremea de acolo în locul orei noastre, pe o etichetă mai discretă; încă două camere de acvariu.
- en: Typing shows how far the next key is (the keys being learnt fill up, and the line says which key needs more care or speed), games still closed are shown with the number of keys that opens them, a new key or game is celebrated, and the tune is as loud as the voice.
  ro: Tastez arată cât mai e până la tasta următoare (tastele se umplu, iar rândul spune care tastă mai cere atenție sau viteză), jocurile încă închise apar cu numărul de taste care le deschide, o tastă sau un joc nou e sărbătorit, iar melodia se aude cât vocea.
- en: Lessons: every subject a child has gets its own card in the sky, so the multiplication table (×) is always one press away; the table is its own line on the parent page, released
  ro: Lecții: fiecare materie a copilului are cardul ei pe cer, deci tabla înmulțirii (×) e mereu la o apăsare; tabla are rândul ei pe pagina părintelui, eliberată
- en: Lessons: the multiplication table is one path for every child (×2, ×3, ×4, mixed up to 4, ×5, ×10, … mixed up to 10): a child who knows it is asked straight away and moves on fast, one who doesn't is shown each new fact first; "quick" follows age
  ro: Lecții: tabla înmulțirii e un singur drum pentru orice copil (cu 2, 3, 4, amestecat până la 4, cu 5, 10, … amestecat până la 10): un copil care o știe e întrebat direct și trece repede mai departe, unul care n-o știe vede întâi fiecare înmulțire nouă; „repede” ține cont de vârstă
- en: Bluetooth keyboards: the Windows key is Home; Backspace goes back on the typing lesson's menus; a keyboard's PIN shown on the wall now completes the pairing
  ro: Tastaturi Bluetooth: tasta Windows e Acasă; Backspace merge înapoi în meniurile lecției de tastat; PIN-ul unei tastaturi arătat pe perete finalizează acum asocierea
- en: Lessons: the multiplication table as its own subject, stage by stage (×2, then ×3… for the young; up to 4, then up to 10 for the older): each new fact is shown first, then asked, and a stage is known once every fact is right and quick on two days; a map of the table at the end of each round
  ro: Lecții: tabla înmulțirii ca materie separată, pe etape (cu 2, apoi cu 3… pentru cel mic; până la 4, apoi până la 10 pentru cel mare): fiecare înmulțire nouă e arătată întâi, apoi întrebată, iar o etapă e știută când fiecare înmulțire e corectă și rapidă în două zile; harta tablei la sfârșitul fiecărei runde
- en: Lessons: "Care metodă?" for word problems: pick the method a problem needs (with why, when it is the wrong one) and its first step; division only for what is already known by multiplication, and known only once quick
  ro: Lecții: „Care metodă?” la probleme: alegi metoda de care are nevoie problema (cu explicație, dacă nu e cea bună) și primul pas; împărțirile doar pentru ce se știe deja la înmulțire și socotite știute doar când merg repede
- en: Lessons: every projector now knows what a child did on any other one (one history for the whole house)
  ro: Lecții: fiecare proiector știe acum ce a făcut un copil pe oricare altul (un singur istoric pentru toată casa)
- en: Word problems: a wrong step says why it is wrong; after a missed problem a worked example comes back; small numbers first; after a round that went badly another subject comes first that day
  ro: Probleme: un pas greșit spune de ce e greșit; după o problemă greșită revine un exemplu rezolvat; întâi numere mici; după o rundă care n-a mers, în ziua aceea urmează altă materie
- en: Reading: 90 more picture words, sentences to read (pick the picture that completes them), a round for ă, â, î, ș and ț, pictures of words that start alike, and a word counts as known only once it is read without labouring
  ro: Citire: încă 90 de cuvinte cu imagini, propoziții de citit (alegi imaginea care le completează), o rundă pentru ă, â, î, ș și ț, imagini ale unor cuvinte care încep la fel, iar un cuvânt e socotit știut abia când e citit fără efort
- en: During a child's lesson the other walls stay dark: a wall that restarts goes dark again, and a key on another wall no longer lights them (Power still switches the whole room).
  ro: Cât timp un copil are lecție, ceilalți pereți rămân stinși: un perete repornit se stinge din nou, iar o tastă pe alt perete nu-i mai aprinde (Power tot stinge sau aprinde toată camera).
- en: Power on the remote turns the whole room off when any projector in it is lit (and the whole room on when all are dark); a projector no longer refuses to turn off because it is warm
  ro: Butonul Power de pe telecomandă stinge toată camera când oricare proiector din ea e aprins (și o aprinde toată când toate sunt stinse); un proiector nu mai refuză să se stingă pentru că e cald
- en: While a projector in the room is on, the volume, arrows and OK only reach it; a dark projector lights up only for Home or Power. A key wakes only the projectors of its own room
  ro: Cât un proiector din cameră e aprins, volumul, săgețile și OK ajung doar la el; un proiector stins se aprinde doar la Home sau Power. O tastă trezește doar proiectoarele din camera ei
- en: Home Assistant and scripts can turn a projector off right after turning it on (the 30 s wait is gone); only a loop of more than 6 switches in 2 minutes is refused
  ro: Home Assistant și scripturile pot stinge un proiector imediat după ce l-au aprins (nu mai trebuie așteptat 30 s); se refuză doar o buclă de peste 6 comutări în 2 minute
- en: Stick Fight, light painting, Embers and Skin calibrate the Kinect first when it was never calibrated, is off or has moved, then start by themselves (Pong needs no calibration)
  ro: Stick Fight, pictura cu lumină, Embers și Skin calibrează întâi Kinect-ul când n-a fost calibrat niciodată, calibrarea e greșită sau s-a mișcat, apoi pornesc singure (Pong nu are nevoie de calibrare)
- en: Windows (Ferestre): live cameras as big windows on the walls, a modern PVC window or a monitor: your own NVR cameras (added from Frigate in one go) and a few from around the world. Each wall shows its own windows, the walls without one go dark, and a camera's sound plays through its projector. Chosen and placed on the web page Library > Windows.
  ro: Ferestre: camere live ca niște ferestre mari pe pereți, termopan sau monitor: camerele voastre din NVR (adăugate din Frigate dintr-o dată) și câteva din lume. Fiecare perete își arată ferestrele, pereții fără fereastră se sting, iar sunetul unei camere se aude prin proiectorul ei. Se aleg și se așază din pagina web Bibliotecă > Ferestre.
- en: Home Assistant can put a camera over whatever the walls show, apps such as YouTube or Plex included, for 10 seconds (the action polyorama.show_camera), for example when someone rings; the app below pauses while the camera's sound plays and goes on by itself.
  ro: Home Assistant poate pune o cameră peste orice arată pereții, inclusiv peste aplicații ca YouTube sau Plex, timp de 10 secunde (acțiunea polyorama.show_camera), de exemplu când sună cineva la ușă; aplicația de dedesubt se oprește cât se aude sunetul camerei și pornește singură după.
- en: Automatic updates look for a new version each time the lamp is switched off, and download and install it only while the lamp is off, so nobody sees them.
  ro: Actualizările automate caută o versiune nouă de fiecare dată când se stinge lampa și o descarcă și o instalează doar cât lampa e stinsă, așa că nu le vede nimeni.
- en: An app on a projector (YouTube, Plex) gives way like any scene: when you start a scene, a video or the light, press Stop or Home, that projector comes back to the room and the app's playback pauses. The phone and the web page now see which projector has an app in front, whoever opened it, and can close it; "Open the menu on this wall" works over an app too
  ro: O aplicație de pe un proiector (YouTube, Plex) cedează locul ca orice scenă: când pornești o scenă, un video sau lumina, apeși Stop sau Home, proiectorul acela revine la cameră, iar redarea aplicației se oprește. Telefonul și pagina web văd acum pe ce proiector e o aplicație în față, oricine a deschis-o, și o pot închide; „Deschide meniul pe acest perete” merge și peste o aplicație
- en: An app moves from one projector to another: on the phone, tap the projector that shows it and choose "Move YouTube to ...". YouTube carries on with the same video at the same place. The phone's remote keys (arrows, OK, Back, play/pause) now also reach an app in front of the projector they are aimed at
  ro: O aplicație se mută de pe un proiector pe altul: pe telefon, atinge proiectorul pe care rulează și alege „Move YouTube to ...”. YouTube continuă același video din același loc. Tastele telecomenzii de pe telefon (săgeți, OK, Înapoi, redare/pauză) ajung acum și la aplicația din fața proiectorului spre care sunt îndreptate

## 2026-12-11
- en: Tastez, touch typing on a Bluetooth keyboard for the children and for guests: fireflies, meteors, a story read aloud, races against your own ghost and free writing; every right key plays the next note of a tune, and new keys open as the fingers learn them. In test until a parent releases it.
  ro: Tastez, scris cu zece degete pe o tastatură Bluetooth, pentru copii și pentru musafiri: licurici, meteori, o poveste citită cu voce tare, curse cu propria fantomă și scris liber; fiecare tastă corectă cântă nota următoare dintr-o melodie, iar tastele noi se deschid pe măsură ce degetele le învață. În test până când un părinte îl eliberează.
- en: The children's lessons can speak: fono reads the instructions, "here's how" after a mistake, the end of a round, the reading words and the word problems (never a child's name). Each line is kept on the projector after its first use.
  ro: Lecțiile copiilor pot vorbi: fono citește instrucțiunile, „uite cum” după o greșeală, sfârșitul rundei, cuvintele de citit și problemele (niciodată numele unui copil). Fiecare frază rămâne pe proiector după prima folosire.
- en: Reading for children up to grade 2: read a word and pick its picture, hear a word and build it from its syllables, and the letter groups ce, ci, che, chi, ge, gi, ghe, ghi.
  ro: Citit pentru copiii până în clasa a II-a: citește cuvântul și alege-i poza, ascultă cuvântul și construiește-l din silabe, și grupurile de litere ce, ci, che, chi, ge, gi, ghe, ghi.
- en: Word problems from grade 3: sum and difference, sum and ratio, difference and ratio, and working backwards, solved step by step on a drawn bar model with the remote; a new type starts with a worked example.
  ro: Probleme din clasa a III-a: suma și diferența, suma și câtul, diferența și câtul, mersul invers, rezolvate pas cu pas pe un desen, cu telecomanda; un tip nou începe cu un exemplu rezolvat.
- en: New lessons stay in test until a parent releases them on the web page (Learn > What the children get); an adult test profile sees them first, never shows among the children on the wall, and opens any lesson on the wall with one tap. The menu card is now called Lessons.
  ro: Lecțiile noi rămân în test până le lansează un părinte din pagina web (Învățăm > Ce primesc copiii); un profil de test pentru adulți le vede primul, nu apare niciodată printre copii pe perete și deschide orice lecție pe perete dintr-o atingere. Cardul din meniu se numește acum Lecții.
- en: Learn: "Open on the wall" from the web page works when the lessons are already open on that wall (it showed "Who is learning?" instead).
  ro: Învățăm: „Deschide pe perete” din pagina web merge și când lecțiile sunt deja deschise pe acel perete (arăta „Cine învață acum?”).
- en: Bluetooth keyboards (classic and BLE): the wall, the phone and the web show the code to type when pairing; the keyboard commands the active wall like a controller (arrows, Enter, Esc and Backspace = Back, 1-9 pick the wall) and its keys that would open other apps are ignored
  ro: Tastaturi Bluetooth (clasice și BLE): peretele, telefonul și web-ul arată codul de scris la asociere; tastatura comandă peretele activ ca un controler (săgeți, Enter, Esc și Backspace = înapoi, 1-9 aleg peretele), iar tastele care ar deschide alte aplicații sunt ignorate
- en: Muse lab (Discover): five short recordings with the Muse headband, each saved on its own: a mind reader that tries to guess the symbol you picked, eyes, face, breathing and breath holds.
  ro: Laborator Muse (Descoperă): cinci înregistrări scurte cu banda Muse, fiecare salvată separat: un cititor de gânduri care încearcă să ghicească simbolul ales de tine, ochi, față, respirație și ținerea respirației.
- en: Muse Live's Heart page shows how fast you breathe, how strong the pulse is against the start and whether oxygen is rising or falling; the head on the Motion page raises its brows and looks where you look.
  ro: Pagina Inimă din Muse Live arată cât de repede respiri, cât de puternic e pulsul față de început și dacă oxigenul crește sau scade; capul de pe pagina Mișcare ridică sprâncenele și privește unde privești.
- en: Automatic updates work again on projectors running Android 11 (HY300): every update check failed there.
  ro: Actualizările automate merg din nou pe proiectoarele cu Android 11 (HY300): acolo fiecare verificare de actualizare eșua.
- en: Settings show only what each projector can do: without a Kinect its settings are hidden, with one line saying where to plug it in; with the Kinect switched off they are greyed. The phone now shows the selected projector's own values, and Auto align and Auto focus are on the phone and the projector's menu.
  ro: Setările arată doar ce poate face fiecare proiector: fără Kinect, setările lui sunt ascunse, cu un rând care spune unde să-l conectezi; cu Kinectul oprit sunt estompate. Telefonul arată acum valorile proiectorului ales, iar Aliniere automată și Focalizare automată sunt pe telefon și în meniul proiectorului.
- en: The projector's own camera: a live view on the phone and the web, a stream for your NVR and Home Assistant (off by default), and, if you turn it on, focus and squaring by itself after the projector is moved.
  ro: Camera proiectorului: imagine în direct pe telefon și pe web, flux pentru NVR și Home Assistant (oprit implicit) și, dacă o pornești, focalizare și îndreptare singură după ce proiectorul e mutat.

## 2026-12-09
- en: Kinect calibration no longer fails with "no fit" over a stray depth point, works with dark clothes and children, and always keeps at least a partial calibration (from the wall alone when nobody steps in, or with Wall only). The phone can start it and show the Kinect's live camera.
  ro: Calibrarea Kinect nu mai eșuează cu „no fit” din cauza unui punct de adâncime rătăcit, merge cu haine închise la culoare și cu copii și păstrează mereu măcar o calibrare parțială (doar din perete când nu vine nimeni, sau cu Doar peretele). Telefonul o poate porni și poate arăta camera Kinect în direct.
- en: While a child is learning, the other projectors turn their lamps off and whatever played on them stops; they light again when the lesson ends.
  ro: Cât timp un copil învață, celelalte proiectoare își sting lampa și se oprește ce rulau; se aprind din nou când se termină lecția.
- en: The children's lessons are in the menu: a new section, Learn, after Discover. Maths is its first card; it asks who is learning, then the child answers by walking and jumping or with the remote.
  ro: Lecțiile copiilor sunt în meniu: o secțiune nouă, Învățăm, după Descoperă. Matematica e primul card; întreabă cine învață, apoi copilul răspunde mergând și sărind sau cu telecomanda.
- en: HY450 and HY350 Max: a short press of Power switches the lamp off and on, as on the other projectors, instead of a 15-second countdown to power off. A long press still turns the projector off.
  ro: HY450 și HY350 Max: o apăsare scurtă pe Power stinge și aprinde lampa, ca la celelalte proiectoare, în loc de numărătoarea de 15 secunde până la oprire. O apăsare lungă încă oprește proiectorul.
- en: The clean-up of factory apps no longer turns Plex off, and removes the unused ones (OfficeSuite, the screensaver) to free space.
  ro: Curățarea aplicațiilor din fabrică nu mai oprește Plex și le șterge pe cele nefolosite (OfficeSuite, screensaver-ul) ca să elibereze spațiu.
- en: Cast from a phone's YouTube to a wall: tap the cast button on the phone and pick "Polyorama" with the wall's name. The wall lights, opens YouTube by itself and goes back to Polyorama when you stop casting. The phone's volume buttons and slider move the room's volume (YouTube's own volume goes back to 90 at once), and a wall answers the phone's search twice so it doesn't drop out of the list
  ro: Trimite din YouTube de pe telefon pe un perete: apasă butonul de proiectare pe telefon și alege "Polyorama" cu numele peretelui. Peretele se aprinde, deschide singur YouTube și revine la Polyorama când oprești proiectarea. Butoanele și glisorul de volum ale telefonului schimbă volumul camerei (volumul propriu al YouTube revine imediat la 90), iar un perete răspunde de două ori la căutarea telefonului, ca să nu dispară din listă
- en: Snow Globe: the music box now plays Romanian carols (O, ce veste minunată, Trei păstori, Steaua sus răsare, Bună dimineața la Moș Ajun, Astăzi s-a născut Hristos, Sus la poarta Raiului, Domn, Domn să-nălțăm) and Sorcova at New Year. The fire is real flames, fireworks can be heard, and Santa stays home at New Year.
  ro: Globul de zăpadă: cutia muzicală cântă acum colinde românești (O, ce veste minunată, Trei păstori, Steaua sus răsare, Bună dimineața la Moș Ajun, Astăzi s-a născut Hristos, Sus la poarta Raiului, Domn, Domn să-nălțăm) și Sorcova de Revelion. Focul e din flăcări adevărate, artificiile se aud, iar Moș Crăciun rămâne acasă de Revelion.
- en: Red-blue glasses calibration has a new page, Leak: it puts a number on how much of the other eye's picture each lens lets through, so two pairs of glasses can be compared in a minute
  ro: Calibrarea ochelarilor roșu-albaștri are o pagină nouă, Scăpări: arată printr-un număr cât din imaginea celuilalt ochi lasă să treacă fiecare lentilă, așa că două perechi de ochelari se pot compara într-un minut
- en: Anaglyph has a new setting, Depth: At the wall (as before) or Out into the room, where each shape travels from behind the wall out towards you and back, one wall after the other, as far out as each wall shows cleanly
  ro: Anaglyph are o setare nouă, Adâncime: La perete (ca până acum) sau Iese în cameră, unde fiecare formă călătorește din spatele peretelui spre tine și înapoi, perete după perete, atât cât arată curat fiecare perete
- en: Red-blue glasses are calibrated wall by wall: on the page Deeper the remote changes the wall it is on, its red and other brightness and how far out of the wall it shows one clean picture (Reach). A brighter wall holds less, so each wall keeps its own values; Settings, Room has the room's
  ro: Ochelarii roșu-albaștri se calibrează perete cu perete: pe pagina Mai adânc telecomanda schimbă peretele pe care se află, luminozitatea roșie și cealaltă și cât de departe în fața peretelui arată o singură imagine curată (Cât iese). Un perete mai luminos ține mai puțin, așa că fiecare perete își păstrează valorile; în Setări, Cameră sunt ale camerei

## 2026-12-08
- en: Snow Globe: the Christmas lights are rebuilt. Every bulb on the great tree and on the strings along the houses is now a light of its own, with a bright core and a soft halo, and the glow on the needles, the walls and the snow follows it: seven light programmes (a wave, a chase and a spiral up the tree, twinkles, filling up, breathing, two halves taking turns), warm white at Christmas, champagne, magenta, ice and cyan at New Year. The coloured patches on windows and decorations are gone; a TV or a party behind a window now colours only its glass.
  ro: Globul de zăpadă: luminile de Crăciun sunt refăcute. Fiecare bec din bradul mare și de pe ghirlandele caselor e acum o lumină de sine stătătoare, cu miez strălucitor și halou moale, iar lumina de pe ace, pe pereți și pe zăpadă îl urmează: șapte programe de lumini (un val, o urmărire și o spirală care urcă pe brad, sclipiri, umplere, respirație, două jumătăți pe rând), alb cald de Crăciun, șampanie, magenta, gheață și cyan de Anul Nou. Petele colorate de pe ferestre și decorațiuni au dispărut; un televizor sau o petrecere din spatele unei ferestre colorează acum doar geamul.
- en: Snow Globe: drawn at the projector's full 1920x1080 where the wall keeps 30 frames a second, and at 1280x720 by itself where it does not.
  ro: Globul de zăpadă: desenat la rezoluția completă a proiectorului, 1920x1080, acolo unde peretele ține 30 de cadre pe secundă, și singur la 1280x720 acolo unde nu.

- en: Snow Globe, New Year: the village is dressed for the party (a stage on the square, paper lanterns, a bonfire and torches by the pond, torches up to the church), the year stands in marquee bulbs over the stage, fireworks come in eight kinds, each with its own sound. The ice shimmers, the fire burns, the lights run a real controller's programmes, and now and then something watches from the forest.
  ro: Globul de zăpadă, Revelion: satul e gătit de petrecere (o scenă în piață, lampioane, foc de tabără și făclii la iaz, făclii până la biserică), anul stă scris din becuri deasupra scenei, artificiile sunt de opt feluri, fiecare cu sunetul lui. Gheața lucește, focul arde, luminițele rulează programele unui controler adevărat, iar din când în când ceva privește din pădure.

## 2026-12-07
- en: New scene, Snow Globe: the room is inside a snow globe holding a Romanian village on a winter night. The square with the great tree and the clock tower, a street of Saxon houses whose Advent windows open one a day, a frozen pond with skaters, the fortified church on its hill, snow falling all round. Santa's sleigh flies round the whole room, carolers sing at a door with the Star, the village lights up house by house, shooting stars cross the sky; at New Year a sign of light bulbs shows the coming year, counts down the last ten seconds on every wall and fireworks burst over the church. Shake the DualShock (or jump in front of the Kinect) to shake the globe; Triangle (or both hands up) calls the sleigh, Square a shooting star, R2 a firework, L2 makes the lights twinkle. The street's string lights run a light show, someone passes behind a curtain now and then; at New Year the bulbs turn to colours, "La mulți ani!" hangs over the street and fireworks go up far off all evening. On the ceiling a night sky with the snow coming down, on the floor lamplit snow where unseen feet leave prints. Snow: light or blizzard. Christmas or New Year follows the date. Its pictures download the first time it plays and appear as they arrive.
  ro: Scenă nouă, Globul de zăpadă: camera e în interiorul unui glob de zăpadă cu un sat românesc într-o noapte de iarnă. Piața cu bradul mare și turnul cu ceas, o stradă de case săsești ale căror ferestre de Advent se deschid câte una pe zi, un iaz înghețat cu patinatori, biserica fortificată pe deal, zăpadă care cade de jur împrejur. Sania lui Moș Crăciun zboară în jurul întregii camere, colindătorii cântă la o poartă cu Steaua, satul se aprinde casă cu casă, stele căzătoare traversează cerul; de Anul Nou o firmă din becuri arată anul care vine, numără ultimele zece secunde pe fiecare perete, iar artificiile se aprind deasupra bisericii. Scutură DualShock-ul (sau sari în fața Kinectului) ca să scuturi globul; Triunghi (sau ambele mâini sus) cheamă sania, Pătrat o stea căzătoare, R2 un artificiu, L2 face luminile să sclipească. Ghirlandele de pe stradă fac un joc de lumini, din când în când cineva trece prin spatele unei perdele; de Anul Nou becurile devin colorate, „La mulți ani!” atârnă deasupra străzii și artificii urcă în depărtare toată seara. Pe tavan un cer de noapte din care cade zăpada, pe podea zăpadă luminată de felinar în care pași nevăzuți lasă urme. Zăpadă: ușoară sau viscol. Crăciunul sau Anul Nou urmează data. Imaginile se descarcă prima dată când pornește și apar pe măsură ce sosesc.
- en: Auto focus (HY450) finds the sharpest picture in seconds instead of minutes: it watches every camera frame while the lens moves, starts back the way the lens was moved since it was last sharp, and only says done when it ended within a hair of the sharpest it saw. The projector's own autofocus is off for good, and its switch is gone: after a restart or a bump it moved the lens by itself
  ro: Focalizarea automată (HY450) găsește imaginea cea mai clară în câteva secunde în loc de minute: urmărește fiecare cadru al camerei cât timp se mișcă obiectivul, pornește înapoi în direcția în care a fost mișcat de când a fost ultima dată clar și spune că a terminat doar când s-a oprit aproape exact la cea mai clară imagine văzută. Focalizarea automată proprie a proiectorului e oprită definitiv, iar comutatorul ei a dispărut: după o repornire sau o lovitură mișca singură obiectivul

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
