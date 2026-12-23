package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.floor

/**
 * What the children learn in each world (owner 2026-11-27: "Pe peretele principal trebuie să ne
 * învețe ceva ... minim 10 chestii [pe eră], dar nu ca un puhoi de informație: relaxat și aleator
 * ... potrivit pentru copiii de 10-11 ani, ca să nu se sperie și să vrea să învețe").
 *
 * Some twenty true things per world, short enough to read from across the room in two or three lines, said by the narrator
 * and shown on the wall ahead, and among them a few questions to dream about, only said ([WONDERS]). One comes about every
 * minute (a slot of [SLOT_S], somewhere in its first part), what was told longest ago last ([Told]). Never while the world's
 * own mystery goes on. Recorded as `<era>NN` in their order here (`tools/timemachine/lines/lessons-*.json`): new ones go last.
 */
object TimeMachineFacts {
    /** [card] = its words are shown too. */
    class Fact(val ro: String, val en: String, val card: Boolean = true) {
        fun text(lang: String) = if (lang == "ro") ro else en
    }

    private fun f(ro: String, en: String) = Fact(ro, en)

    val BY_ERA: Map<TimeMachine.Era, List<Fact>> = mapOf(
        TimeMachine.Era.DINOSAURS to listOf(
            f("Sauropodele au fost cele mai mari animale care au mers vreodată pe uscat. Unele cântăreau cât zece elefanți.",
                "Sauropods were the biggest animals that ever walked on land. Some weighed as much as ten elephants."),
            f("Păsările de azi se trag din dinozauri. Când vezi o vrabie, te uiți de fapt la un dinozaur mic!",
                "Today's birds come from dinosaurs. When you see a sparrow, you are looking at a tiny dinosaur!"),
            f("Mulți dinozauri aveau pene, chiar dacă nu puteau zbura.",
                "Many dinosaurs had feathers, even though they could not fly."),
            f("Pterozaurii nu erau dinozauri, ci verii lor zburători. Cei mai mari aveau aripi lungi de zece metri.",
                "Pterosaurs were not dinosaurs but their flying cousins. The biggest had wings ten metres across."),
            f("Tiranozaurul avea dinți cât o banană și cea mai puternică mușcătură dintre toate animalele de uscat.",
                "A T. rex had teeth as long as a banana and the strongest bite of any land animal ever."),
            f("Acum 66 de milioane de ani nu exista niciun om. Primii oameni au apărut mult, mult mai târziu.",
                "Sixty-six million years ago there were no people at all. The first humans came much, much later."),
            f("Ferigile din jurul nostru creșteau înaintea dinozaurilor și cresc și azi în pădurile noastre.",
                "The ferns around us grew before the dinosaurs, and they still grow in our forests today."),
            f("Cele mai mari ouă de dinozaur erau cam cât o minge de fotbal. Puii erau mici și creșteau repede.",
                "The biggest dinosaur eggs were about the size of a football. The babies were small and grew fast."),
            f("Aflăm despre dinozauri din fosile: oase care, în milioane de ani, s-au transformat încet în piatră.",
                "We know about dinosaurs from fossils: bones that slowly turned into stone over millions of years."),
            f("În România au trăit dinozauri pitici, pe o insulă aflată unde e azi Țara Hațegului.",
                "Dwarf dinosaurs lived in Romania, on an island where the Hațeg valley is today."),
            f("Pe vremea dinozaurilor Pământul era mai cald decât azi, iar la poli nu era gheață.",
                "In the time of the dinosaurs the Earth was warmer than today, with no ice at the poles."),
            f("Dinozaurii au trăit pe Pământ peste 160 de milioane de ani. Oamenii sunt aici abia de 300.000 de ani.",
                "Dinosaurs lived on Earth for over 160 million years. People have been here for only 300,000."),
            f("Între stegozaur și tiranozaur au trecut mai mulți ani decât între tiranozaur și noi.",
                "More years passed between the Stegosaurus and the T. rex than between the T. rex and us."),
            f("Nimeni nu știe cum suna un dinozaur. Poate că nu răgea, ci scotea un huruit adânc, pe care îl simțeai în piept.",
                "No one knows what a dinosaur sounded like. Perhaps it did not roar, but made a deep rumble you could feel in your chest."),
            f("Velociraptorul adevărat era cât un curcan și avea pene.",
                "The real Velociraptor was the size of a turkey, and it had feathers."),
            f("Unii dinozauri își cloceau ouăle, ca păsările. S-au găsit fosile chiar pe cuib.",
                "Some dinosaurs sat on their eggs, like birds. Fossils have been found still on the nest."),
            f("Un asteroid lat de zece kilometri a pus capăt lumii lor. Urma lui se află și azi în Mexic.",
                "An asteroid ten kilometres wide ended their world. The mark it left is still there, in Mexico."),
            f("Pe vremea lor ziua era mai scurtă: avea cam 23 de ore și jumătate.",
                "In their time the day was shorter: about twenty-three and a half hours."),
            f("Tiranozaurul avea brațe de numai un metru, dar cu ele putea ridica mai mult decât orice om.",
                "A T. rex had arms only one metre long, but they were stronger than any person's."),
            f("Primele flori din lume au înflorit pe vremea dinozaurilor.",
                "The first flowers in the world bloomed in the time of the dinosaurs."),
        ),
        TimeMachine.Era.ICE to listOf(
            f("Mamutul lânos avea blană groasă și urechi mici, ca să nu-i fie frig.",
                "The woolly mammoth had thick fur and small ears, to keep the cold out."),
            f("Colții unui mamut puteau fi lungi de patru metri, cât o mașină.",
                "A mammoth's tusks could be four metres long, as long as a car."),
            f("Un mamut mânca până la 180 de kilograme de iarbă pe zi!",
                "A mammoth could eat up to 180 kilograms of grass in a single day!"),
            f("Acum, în nordul Europei, gheața era groasă de peste un kilometru.",
                "Right now, in the north of Europe, the ice is more than a kilometre thick."),
            f("Marea era mai jos cu 120 de metri, așa că oamenii puteau merge pe jos din Asia până în America.",
                "The sea was 120 metres lower, so people could walk all the way from Asia to America."),
            f("Oamenii epocii de gheață pictau animale pe pereții peșterilor, la lumina focului.",
                "Ice age people painted animals on the walls of caves, by the light of the fire."),
            f("Cântau la flaute făcute din oase de pasăre. Cel mai vechi flaut găsit are peste 40.000 de ani.",
                "They played flutes made from bird bones. The oldest one ever found is over 40,000 years old."),
            f("Câinii sunt cei mai vechi prieteni ai oamenilor: s-au îmblânzit din lupi chiar în epoca de gheață.",
                "Dogs are people's oldest friends: they were tamed from wolves during the ice age."),
            f("Oamenii își coseau haine din blană cu ace făcute din os.",
                "People sewed their clothes from furs, with needles made of bone."),
            f("Și rinocerul lânos avea blană, și un corn lung pe nas.",
                "The woolly rhinoceros had fur too, and a long horn on its nose."),
            f("Ultimii mamuți au trăit pe o insulă până acum 4000 de ani, când piramidele Egiptului erau deja ridicate.",
                "The last mammoths lived on an island until 4,000 years ago, when the pyramids of Egypt were already built."),
            f("Aurora boreală strălucește când particule venite de la Soare ating aerul de foarte sus.",
                "The northern lights glow when tiny particles from the Sun hit the air high above us."),
            f("Gheața plutește fiindcă e mai ușoară decât apa. De aceea, sub lacul înghețat, peștii trăiesc liniștiți.",
                "Ice floats because it is lighter than water. That is why fish live on quietly under a frozen lake."),
            f("Unii oameni își făceau case din oase de mamut, acoperite cu piei.",
                "Some people built houses out of mammoth bones, covered with hides."),
            f("Zăpada scârțâie sub pași pentru că se rup mii de cristale mici de gheață.",
                "Snow creaks under your feet because thousands of tiny ice crystals are breaking."),
            f("Leii de peșteră trăiau și pe la noi. Erau mai mari decât leii de azi.",
                "Cave lions lived in our part of the world too. They were bigger than the lions of today."),
            f("Ursul de peșteră dormea toată iarna. În Peștera Urșilor, din Apuseni, i se văd și azi oasele.",
                "The cave bear slept all winter. In the Bears' Cave in Romania you can still see its bones."),
            f("În pământul înghețat din Siberia s-au găsit pui de mamut aproape întregi, după zeci de mii de ani.",
                "In the frozen ground of Siberia, baby mammoths have been found almost whole, after tens of thousands of years."),
            f("Gheața adâncă din Antarctica păstrează bule de aer vechi de sute de mii de ani. Din ele aflăm cum era vremea.",
                "Deep ice in Antarctica keeps bubbles of air hundreds of thousands of years old. They tell us what the climate was like."),
            f("Urletul unui lup se aude, pe câmp deschis, de la aproape zece kilometri.",
                "On open ground, a wolf's howl can be heard almost ten kilometres away."),
        ),
        // the stone age (owner 2026-11-28: "situri arheologice faimoase și lecții pe care copiii pot să le învețe")
        TimeMachine.Era.STONE to listOf(
            f("Epoca de piatră se numește așa pentru că oamenii își făceau uneltele din piatră. A ținut peste trei milioane de ani.",
                "It is called the Stone Age because people made their tools from stone. It lasted more than three million years."),
            f("Cremenea lovită cu altă piatră se desface în așchii tăioase ca briciul: din ele se făceau cuțite, răzuitoare și vârfuri.",
                "Flint struck with another stone breaks into flakes as sharp as a razor, made into knives, scrapers and spear points."),
            f("Focul se aprindea lovind cremenea de o piatră cu fier, ca scânteile să cadă pe iască uscată.",
                "People made fire by striking flint on an iron stone, so the sparks fell on dry tinder."),
            f("Primii câini au fost lupi care s-au apropiat de focurile oamenilor. Așa au devenit prietenii și paznicii lor.",
                "The first dogs were wolves that came close to people's fires. In time they became their friends and guards."),
            f("La Göbekli Tepe, în Turcia, stâlpii de piatră au sculptate vulpi și mistreți. E cu 6000 de ani mai vechi decât Stonehenge.",
                "At Göbekli Tepe in Turkey, stone pillars are carved with foxes and boars. It is 6,000 years older than Stonehenge."),
            f("În peștera Lascaux, din Franța, oamenii au pictat acum 17.000 de ani peste 600 de animale: cai, cerbi și bouri.",
                "In the Lascaux cave in France, people painted over 600 animals 17,000 years ago: horses, deer and aurochs."),
            f("Culorile erau pământ roșu și galben, adică ocru, și cărbune. Pictorii suflau vopseaua prin oase goale, ca printr-un pai.",
                "Their paints were red and yellow earth, called ochre, and charcoal. Painters blew paint through hollow bones, like a straw."),
            f("Bourul era un taur sălbatic uriaș. Capul de pe vechea stemă a Moldovei e un bour.",
                "The aurochs was a huge wild bull. The head on the old coat of arms of Moldavia is an aurochs."),
            f("La Lepenski Vir, pe Dunăre, lângă Porțile de Fier, pescarii sculptau în piatră capete jumătate om, jumătate pește.",
                "At Lepenski Vir on the Danube, by the Iron Gates, fishermen carved stone heads that are half human, half fish."),
            f("În Peștera cu Oase, din Banat, s-au găsit unele dintre cele mai vechi oase de oameni ca noi din Europa: au 40.000 de ani.",
                "In the Cave with Bones in Romania were found some of the oldest bones of people like us in Europe: 40,000 years old."),
            f("Gânditorul de la Hamangia, găsit în Dobrogea, e o statuetă de lut de aproape 7000 de ani. Stă cu capul în palme.",
                "The Thinker of Hamangia, found in Romania, is a clay figure almost 7,000 years old. He sits with his head in his hands."),
            f("Ötzi, omul ghețurilor, a trăit acum 5300 de ani. Avea un topor de cupru, un cuțit de cremene, un arc și ciuperci de leac.",
                "Ötzi the Iceman lived 5,300 years ago. He carried a copper axe, a flint knife, a bow and mushrooms for medicine."),
            f("Acum zece mii de ani oamenii au început să cultive grâu și să crească oi și capre. Așa au apărut primele sate.",
                "Ten thousand years ago people began to grow wheat and keep sheep and goats. That is how the first villages began."),
            f("Stonehenge, în Anglia, a fost ridicat acum 5000 de ani. Unele pietre au fost aduse de la 200 de kilometri, fără roți!",
                "Stonehenge in England was raised 5,000 years ago. Some of its stones came from 200 kilometres away, without wheels!"),
            f("Arheologii sapă cu grijă, strat cu strat. De obicei, cu cât un lucru e mai adânc, cu atât e mai vechi.",
                "Archaeologists dig carefully, layer by layer. Usually, the deeper something lies, the older it is."),
            f("Pe pereții unor peșteri au rămas palme de copii: vopseaua era suflată în jurul mâinii.",
                "On the walls of some caves there are children's hands: the paint was blown around them."),
            f("Când tremura flacăra, animalele pictate păreau că aleargă. Poate că acelea au fost primele desene animate.",
                "When the flame flickered, the painted animals seemed to run. Perhaps those were the first cartoons."),
            f("Liliecii văd cu urechile: strigă atât de subțire, încât noi nu-i auzim, și ascultă ecoul.",
                "Bats see with their ears: they call so high that we cannot hear them, and listen to the echo."),
            f("Stalactitele cresc foarte încet: cam un centimetru într-o sută de ani.",
                "Stalactites grow very slowly: about one centimetre in a hundred years."),
            f("Ecoul e chiar vocea ta, care se lovește de perete și se întoarce la tine.",
                "An echo is your own voice, bouncing off the wall and coming back to you."),
        ),
        TimeMachine.Era.EGYPT to listOf(
            f("Marea Piramidă a fost cea mai înaltă construcție din lume timp de aproape 4000 de ani.",
                "The Great Pyramid was the tallest building in the world for almost 4,000 years."),
            f("Are peste două milioane de blocuri de piatră, unele mai grele decât un elefant.",
                "It has more than two million stone blocks, some heavier than an elephant."),
            f("Piramidele le-au construit muncitori plătiți, care primeau pâine, ceapă și bere.",
                "The pyramids were built by paid workers, who were given bread, onions and beer."),
            f("Piramidele erau îmbrăcate în piatră albă și netedă, care strălucea în soare.",
                "The pyramids were covered in smooth white stone that shone in the sun."),
            f("Egiptenii scriau cu hieroglife: desene mici pentru sunete și cuvinte.",
                "The Egyptians wrote in hieroglyphs: little pictures for sounds and words."),
            f("Scriau pe papirus, un fel de hârtie făcută din trestia de pe malul Nilului.",
                "They wrote on papyrus, a kind of paper made from the reeds along the Nile."),
            f("În fiecare vară Nilul ieșea din albie și lăsa în urmă mâl negru și roditor. Fără Nil, totul ar fi fost deșert.",
                "Every summer the Nile flooded and left rich black mud behind. Without the Nile, it would all be desert."),
            f("Marea Piramidă a fost construită pentru faraonul Keops, regele Egiptului.",
                "The Great Pyramid was built for Pharaoh Khufu, the king of Egypt."),
            f("Pisicile erau iubite în Egipt. Zeița Bastet avea chiar cap de pisică.",
                "Cats were loved in Egypt. The goddess Bastet even had the head of a cat."),
            f("Egiptenii au făcut un calendar cu 365 de zile, aproape ca al nostru.",
                "The Egyptians made a calendar of 365 days, almost like ours."),
            f("Sfinxul are corp de leu și cap de om și stă de pază lângă piramidele de la Giza.",
                "The Sphinx has a lion's body and a human head, and it keeps watch by the pyramids at Giza."),
            f("Copiii din Egipt se jucau cu mingi, păpuși și un joc de masă numit Senet.",
                "Children in Egypt played with balls, dolls and a board game called Senet."),
            f("Ca să facă o mumie, egiptenilor le trebuiau șaptezeci de zile.",
                "It took the Egyptians seventy days to make a mummy."),
            f("Tutankhamon a ajuns faraon pe la nouă ani.",
                "Tutankhamun became pharaoh when he was about nine."),
            f("Mormântul lui Tutankhamon a fost găsit în 1922, aproape neatins, cu peste cinci mii de obiecte.",
                "Tutankhamun's tomb was found in 1922, almost untouched, with more than five thousand objects inside."),
            f("Cleopatra a trăit mai aproape de vremea noastră decât de vremea în care s-a ridicat Marea Piramidă.",
                "Cleopatra lived closer to our time than to the time the Great Pyramid was built."),
            f("Aproape 1400 de ani, nimeni nu a mai știut să citească hieroglifele. O piatră, Piatra din Rosetta, le-a dezlegat taina.",
                "For almost 1,400 years no one could read hieroglyphs. One stone, the Rosetta Stone, gave their secret away."),
            f("Blocurile de piatră erau trase pe sănii, iar cineva uda nisipul în față, ca să alunece mai ușor.",
                "The stone blocks were pulled on sledges, and someone wet the sand in front to help them slide."),
            f("Cocoașa cămilei nu e plină cu apă, ci cu grăsime: mâncarea ei de drum.",
                "A camel's hump is not full of water but of fat: its food for the road."),
            f("Egiptenii mumificau și animale: pisici, păsări, ba chiar crocodili.",
                "The Egyptians made mummies of animals too: cats, birds, even crocodiles."),
        ),
        TimeMachine.Era.CASTLE to listOf(
            f("Zidurile unui castel puteau fi groase de trei metri.",
                "A castle's walls could be three metres thick."),
            f("Un cavaler începea ca paj la șapte ani, apoi era scutier, și abia pe la 21 de ani devenea cavaler.",
                "A knight began as a page at seven, then became a squire, and was made a knight at about twenty-one."),
            f("O armură întreagă cântărea cam 25 de kilograme, iar cavalerii puteau totuși alerga și urca pe cal.",
                "A full suit of armour weighed about 25 kilograms, and knights could still run and climb onto a horse."),
            f("Castelele aveau un șanț cu apă și un pod care se ridica noaptea.",
                "Castles had a moat full of water and a drawbridge that was raised at night."),
            f("Cărțile se scriau de mână, una câte una. Pentru o singură carte trebuia uneori un an.",
                "Books were written by hand, one at a time. A single book could take a whole year."),
            f("Furculițele erau rare. Oamenii mâncau cu cuțitul, cu lingura și cu degetele.",
                "Forks were rare. People ate with a knife, a spoon and their fingers."),
            f("Oamenii aflau cât e ceasul după clopotele bisericii.",
                "People knew the time of day from the church bells."),
            f("În Europa nu existau încă cartofi, roșii sau porumb. Au venit din America, mult mai târziu.",
                "There were no potatoes, tomatoes or corn in Europe yet. They came from America, much later."),
            f("Fiecare cavaler avea un blazon pe scut, ca să fie recunoscut sub coif.",
                "Every knight had a coat of arms on his shield, so he could be recognised under his helmet."),
            f("Pe atunci Țara Românească era o țară tânără, condusă de primul ei domnitor, Basarab I.",
                "At this time Wallachia, in today's Romania, was a young country, ruled by its first prince, Basarab I."),
            f("Nobilii vânau cu șoimi dresați, care se întorceau pe mâna lor.",
                "Nobles hunted with trained falcons, which flew back to their hand."),
            f("Morile de apă și de vânt măcinau grâul pentru pâine.",
                "Watermills and windmills ground the wheat for bread."),
            f("Unele catapulte uriașe aruncau pietre de o sută de kilograme la peste două sute de metri.",
                "Some giant catapults threw stones of a hundred kilograms more than two hundred metres."),
            f("Povești cu dragoni există în toată lumea. Poate că unele au pornit de la oase uriașe găsite în pământ.",
                "There are dragon stories all over the world. Perhaps some began with giant bones found in the ground."),
            f("Bufnița zboară aproape fără zgomot: penele ei au margini moi, ca un pieptene.",
                "An owl flies almost without a sound: its feathers have soft edges, like a comb."),
            f("Tapiseriile de pe pereți nu erau doar frumoase: țineau și de cald, căci în castel era frig.",
                "The tapestries on the walls were not only beautiful: they kept the cold out, for castles were chilly."),
            f("Învățații din Evul Mediu știau deja că Pământul e rotund.",
                "Scholars in the Middle Ages already knew that the Earth is round."),
            f("Castelul Bran a fost ridicat de brașoveni, după 1377, ca să păzească drumul prin munți.",
                "Bran Castle was built by the people of Brașov, after 1377, to guard the road through the mountains."),
            f("Copiii din castel se jucau cu mingi, titirezi și cai de lemn.",
                "Children in the castle played with balls, spinning tops and wooden horses."),
            f("Sigiliul de ceară arăta dacă o scrisoare fusese deschisă de altcineva.",
                "A wax seal showed whether someone else had opened a letter."),
        ),
        TimeMachine.Era.INTERWAR to listOf(
            f("Bucureștiului i se spunea „Micul Paris”, pentru bulevardele și clădirile lui elegante.",
                "Bucharest was called \"Little Paris\" for its elegant boulevards and buildings."),
            f("Arcul de Triumf din București a fost terminat în 1936.",
                "The Arch of Triumph in Bucharest was finished in 1936."),
            f("Palatul Telefoanelor, gata în 1933, a fost multă vreme cea mai înaltă clădire din București.",
                "The Telephone Palace, finished in 1933, was for a long time the tallest building in Bucharest."),
            f("Pe străzi mergeau tramvaie, trăsuri cu cai și primele automobile.",
                "Trams, horse-drawn carriages and the first motor cars shared the streets."),
            f("Radioul românesc a vorbit pentru prima dată în 1928.",
                "Romanian radio first went on the air in 1928."),
            f("Mickey Mouse a apărut în 1928, într-unul dintre primele desene animate cu sunet.",
                "Mickey Mouse first appeared in 1928, in one of the first cartoons with sound."),
            f("Penicilina, primul antibiotic, a fost descoperită în 1928, aproape din întâmplare.",
                "Penicillin, the first antibiotic, was discovered in 1928, almost by accident."),
            f("În 1932, Smaranda Brăescu a sărit cu parașuta de la peste 7000 de metri: record mondial pentru femei.",
                "In 1932 Smaranda Brăescu jumped with a parachute from over 7,000 metres: a world record for women."),
            f("Parcul Herăstrău, cu lacul lui, a fost deschis în 1936.",
                "Herăstrău Park and its lake opened in 1936."),
            f("Muzeul Satului s-a deschis în 1936, cu case vechi aduse din toată țara.",
                "The Village Museum opened in 1936, with old houses brought from all over the country."),
            f("Primele emisiuni de televiziune la program fix au început în 1936, la Londra.",
                "The first regular television broadcasts began in 1936, in London."),
            f("Planeta pitică Pluto a fost descoperită în 1930.",
                "The dwarf planet Pluto was discovered in 1930."),
            f("Bucureștiul a fost primul oraș din lume luminat cu petrol lampant, în 1857.",
                "Bucharest was the first city in the world lit by kerosene lamps, in 1857."),
            f("În 1906, Traian Vuia s-a ridicat de la pământ cu un avion care pornea singur, pe roțile lui.",
                "In 1906 the Romanian Traian Vuia left the ground in an aeroplane that took off by itself, on its own wheels."),
            f("Primul stilou brevetat a fost inventat de un român, Petrache Poenaru, în 1827. Avea vreo 28 de ani.",
                "A fountain pen was patented in 1827 by a Romanian, Petrache Poenaru. He was about twenty-eight."),
            f("Radiourile aveau lămpi care trebuiau să se încălzească. Întâi se lumina scala, apoi venea muzica.",
                "Radios had valves that needed to warm up. First the dial lit up, and then came the music."),
            f("Filmele abia învățaseră să vorbească. Înainte, la cinema cânta un pianist.",
                "Films had only just learned to talk. Before that, a pianist played in the cinema."),
            f("În București, primul tramvai electric a pornit în 1894. Până atunci îl trăgeau caii.",
                "The first electric tram in Bucharest started in 1894. Before that, horses pulled it."),
            f("La multe telefoane nu formai niciun număr: ridicai receptorul și cereai unei voci să te lege.",
                "On many telephones you dialled no number: you picked up and asked a voice to connect you."),
            f("Oamenii primeau vești urgente prin telegramă și plăteau pentru fiecare cuvânt. De aceea erau foarte scurte.",
                "Urgent news came by telegram, and people paid for each word. That is why they were so short."),
        ),
        TimeMachine.Era.HOME to listOf(
            f("În București trăiesc aproape două milioane de oameni.",
                "Almost two million people live in Bucharest."),
            f("Palatul Parlamentului este a doua cea mai mare clădire de birouri din lume, după Pentagon.",
                "The Palace of the Parliament is the second largest office building in the world, after the Pentagon."),
            f("Metroul din București circulă din 1979.",
                "The Bucharest metro has been running since 1979."),
            f("Sky Tower, cea mai înaltă clădire din România, are 137 de metri.",
                "Sky Tower, the tallest building in Romania, is 137 metres high."),
            f("La Ateneul Român se țin concerte de peste 130 de ani.",
                "Concerts have been held at the Romanian Athenaeum for over 130 years."),
            f("Râul Dâmbovița trece chiar prin mijlocul Bucureștiului.",
                "The Dâmbovița river flows right through the middle of Bucharest."),
            f("Lumina Soarelui ajunge până la noi în opt minute.",
                "Sunlight takes eight minutes to reach us."),
            f("Pământul se învârte o dată în 24 de ore. De aceea avem zi și noapte.",
                "The Earth turns round once every 24 hours. That is why we have day and night."),
            f("Luna se îndepărtează de Pământ cu aproape patru centimetri în fiecare an.",
                "The Moon moves almost four centimetres further away from the Earth every year."),
            f("După apus, prima „stea” de pe cer este adesea planeta Venus.",
                "After sunset, the first \"star\" in the sky is often the planet Venus."),
            f("Inima ta bate de aproape 100.000 de ori pe zi.",
                "Your heart beats about 100,000 times every day."),
            f("Stația Spațială Internațională dă ocolul Pământului de 16 ori pe zi. Uneori o vezi ca pe o stea care se mișcă.",
                "The International Space Station goes round the Earth 16 times a day. Sometimes you can see it as a moving star."),
            f("Când te uiți la stele, privești în trecut: lumina lor a plecat spre noi cu ani în urmă.",
                "When you look at the stars you look into the past: their light set off towards us years ago."),
            f("Fierul din sângele tău și calciul din oasele tale s-au format în stele.",
                "The iron in your blood and the calcium in your bones were made in stars."),
            f("Astronauții chiar călătoresc puțin în timp: după șase luni pe orbită sunt mai tineri cu câteva miimi de secundă.",
                "Astronauts really do travel a little in time: after six months in orbit they are a few thousandths of a second younger."),
            f("Fulgerul e de vreo cinci ori mai fierbinte decât suprafața Soarelui.",
                "Lightning is about five times hotter than the surface of the Sun."),
            f("Ciorile recunosc fețele oamenilor și le țin minte ani întregi.",
                "Crows recognise people's faces and remember them for years."),
            f("În creierul tău sunt cam 86 de miliarde de celule nervoase.",
                "There are about 86 billion nerve cells in your brain."),
            f("Un melc are mii de dinți, atât de mici că nu-i poți vedea.",
                "A snail has thousands of teeth, too small for you to see."),
            f("O pisică doarme cam două treimi din viață.",
                "A cat sleeps for about two thirds of its life."),
        ),
        TimeMachine.Era.FUTURE to listOf(
            f("Nimeni nu știe sigur cum va arăta viitorul. Îl construim chiar noi, cu ideile noastre.",
                "No one knows for sure what the future will look like. We build it ourselves, with our ideas."),
            f("Până în 2150 trec cam cinci generații de oameni.",
                "About five generations of people will live between now and 2150."),
            f("Oamenii de știință lucrează la energia de fuziune: felul în care strălucește Soarele.",
                "Scientists are working on fusion energy: the way the Sun itself shines."),
            f("Azi, un drum până pe Marte durează cam șapte luni. Poate că în viitor va dura doar câteva săptămâni.",
                "Today a trip to Mars takes about seven months. In the future it might take just a few weeks."),
            f("Panourile solare transformă lumina Soarelui direct în electricitate.",
                "Solar panels turn sunlight straight into electricity."),
            f("Lumina de la cea mai apropiată stea, Proxima Centauri, face patru ani până la noi.",
                "Light from the nearest star, Proxima Centauri, takes four years to reach us."),
            f("Roboții învață deja să meargă, să care lucruri și să ajute oamenii.",
                "Robots are already learning to walk, carry things and help people."),
            f("Plantele pot crește și fără pământ, cu rădăcinile în apă. Așa s-ar putea face grădini pe Lună.",
                "Plants can grow without soil, with their roots in water. That is how gardens might grow on the Moon."),
            f("Liftul spațial e o idee: un cablu foarte lung de pe Pământ până în spațiu.",
                "A space elevator is an idea: a very long cable from the Earth all the way up into space."),
            f("Inelul de pe cerul acestei lumi e doar o idee, dar Saturn chiar are inele, din gheață și piatră.",
                "The ring in this sky is only an idea, but Saturn really has rings, made of ice and rock."),
            f("Telescoapele de azi văd galaxii atât de îndepărtate, încât lumina lor a pornit înainte să existe Pământul.",
                "Today's telescopes see galaxies so far away that their light set off before the Earth existed."),
            f("Orașele viitorului ar putea avea copaci pe clădiri, ca să răcorească aerul.",
                "Future cities might have trees growing on their buildings, to keep the air cool."),
            f("Călătoria în viitor chiar e posibilă: cu cât mergi mai repede, cu atât timpul tău trece mai încet.",
                "Travelling into the future really is possible: the faster you go, the slower your time passes."),
            f("Poate că primul om care va păși pe Marte s-a născut deja.",
                "Perhaps the first person who will walk on Mars has already been born."),
            f("Sonda Voyager 1 zboară din 1977 și duce cu ea un disc de aur, cu sunete de pe Pământ.",
                "The Voyager 1 probe has been flying since 1977, carrying a golden record with sounds from Earth."),
            f("Pe Marte, ziua durează aproape cât a noastră, dar anul e aproape de două ori mai lung.",
                "On Mars a day lasts almost as long as ours, but a year is almost twice as long."),
            f("Cunoaștem mai bine suprafața Lunii decât fundul oceanelor.",
                "We know the surface of the Moon better than the bottom of the oceans."),
            f("Un telefon de azi e de mii de ori mai puternic decât calculatorul care i-a dus pe oameni pe Lună.",
                "A phone today is thousands of times more powerful than the computer that took people to the Moon."),
            f("Urmele primilor astronauți sunt încă pe Lună: acolo nu e vânt care să le șteargă.",
                "The first astronauts' footprints are still on the Moon: there is no wind to wipe them away."),
            f("Limba unei balene albastre cântărește cam cât un elefant.",
                "A blue whale's tongue weighs about as much as an elephant."),
        ),
        // the laboratory teaches by its tour ([LabTour]): a lesson of three steps at each mechanism
        TimeMachine.Era.LAB to LabTour.LESSONS,
    )

    /** Questions and thoughts to leave open: they make the children look round, and are only said. */
    val WONDERS: Map<TimeMachine.Era, List<Fact>> = mapOf(
        TimeMachine.Era.DINOSAURS to listOf(
            Fact("Noi suntem singurii oameni... de pe toată planeta.",
                "We are the only people... on the whole planet.", card = false),
            Fact("Credeți că ouăle acelea sunt părăsite... sau mama lor e pe aproape?",
                "Do you think those eggs were left behind... or is their mother near?", card = false),
            Fact("Dacă ar trebui să vă ascundeți aici... unde v-ați ascunde?",
                "If you had to hide here... where would you hide?", card = false),
            Fact("Închideți ochii o clipă. Ce se aude mai aproape: apa sau frunzele?",
                "Close your eyes for a moment. What sounds nearer: the water or the leaves?", card = false),
        ),
        TimeMachine.Era.ICE to listOf(
            Fact("Priviți cerul. Niciun avion, nicio lumină de oraș. Doar noi și stelele.",
                "Look at the sky. No aeroplanes, no city lights. Only us and the stars.", card = false),
            Fact("Dacă ați avea un mamut... ce nume i-ați da?",
                "If you had a mammoth... what would you call it?", card = false),
            Fact("Ascultați cum ninge. Nu se aude nimic. Asta e frumusețea.",
                "Listen to the snow falling. There is no sound at all. That is the beauty of it.", card = false),
            Fact("Cu ce v-ați încălzi, dacă ar trebui să rămâneți aici peste noapte?",
                "How would you keep warm, if you had to stay here for the night?", card = false),
        ),
        TimeMachine.Era.STONE to listOf(
            Fact("Dacă ați lăsa un desen pe peretele ăsta... ce ați desena?",
                "If you left a drawing on this wall... what would you draw?", card = false),
            Fact("Umbrele acelea mari de pe perete... sunt ale noastre?",
                "Those big shadows on the wall... are they ours?", card = false),
            Fact("Întindeți mâinile spre foc. Parcă se simte căldura.",
                "Hold out your hands to the fire. You can almost feel the warmth.", card = false),
            Fact("Peste zece mii de ani, cineva o să găsească urmele noastre. Ce o să creadă?",
                "In ten thousand years someone will find our footprints. What will they think?", card = false),
        ),
        TimeMachine.Era.EGYPT to listOf(
            Fact("Cine credeți că a aprins torțele?",
                "Who do you think lit the torches?", card = false),
            Fact("Dacă ați fi faraoni pentru o zi... ce lege ați da?",
                "If you were pharaoh for a day... what law would you make?", card = false),
            Fact("Pisica aceea... parcă ne urmărește de când am venit.",
                "That cat... I think it has been following us since we came.", card = false),
            Fact("Nu atingeți nimic. Se spune că pereții ăștia țin minte.",
                "Touch nothing. They say these walls remember.", card = false),
        ),
        TimeMachine.Era.CASTLE to listOf(
            Fact("Numărați ferestrele luminate. Erau tot atâtea și adineauri?",
                "Count the lit windows. Were there as many a moment ago?", card = false),
            Fact("Dacă ați fi cavaleri... ce ați avea desenat pe scut?",
                "If you were knights... what would be painted on your shield?", card = false),
            Fact("Ce parolă ați alege pentru poarta castelului?",
                "What password would you choose for the castle gate?", card = false),
            Fact("Vântul ăsta... seamănă cu un cântec.",
                "This wind... it sounds like a song.", card = false),
        ),
        TimeMachine.Era.INTERWAR to listOf(
            Fact("Poate că pe strada asta trece chiar acum străbunica voastră... copil fiind.",
                "Perhaps your great-grandmother is walking down this street right now... as a child.", card = false),
            Fact("Ascultați ploaia pe acoperișuri. Suna la fel și atunci.",
                "Listen to the rain on the roofs. It sounded just the same back then.", card = false),
            Fact("Dacă ați trimite de aici o scrisoare acasă, în viitor... ce ați scrie?",
                "If you could send a letter home from here, into the future... what would you write?", card = false),
            Fact("Oamenii de aici se grăbesc undeva. Oare unde?",
                "The people here are in a hurry. I wonder where they are going.", card = false),
        ),
        TimeMachine.Era.HOME to listOf(
            Fact("Care lume v-a plăcut cel mai mult?",
                "Which world did you like best?", card = false),
            Fact("În spatele fiecărei ferestre luminate... e o poveste.",
                "Behind every lit window... there is a story.", card = false),
            Fact("Într-o zi, cineva o să călătorească în vremea noastră. Ce o să i se pară ciudat?",
                "One day someone will travel to our time. What will they find strange?", card = false),
            Fact("Toate sunt la locul lor. Dar voi... mai sunteți aceiași?",
                "Everything is where it was. But you... are you still the same?", card = false),
        ),
        TimeMachine.Era.FUTURE to listOf(
            Fact("Dacă ați lăsa un mesaj pentru oamenii de aici... ce le-ați spune?",
                "If you left a message for the people here... what would you tell them?", card = false),
            Fact("Cum credeți că se joacă, aici, copiii?",
                "How do you think children play here?", card = false),
            Fact("Ce ați inventa voi... dacă ați putea inventa orice?",
                "What would you invent... if you could invent anything?", card = false),
            Fact("Poate că cineva de aici... vă poartă numele.",
                "Perhaps someone here... has your name.", card = false),
        ),
    )

    /** What is told in each world, and the names of its recordings. */
    val POOL: Map<TimeMachine.Era, List<Pair<String, Fact>>> = BY_ERA.mapValues { (e, l) ->
        l.mapIndexed { i, f -> e.key + (if (i < 10) "0" else "") + i to f } + WONDERS[e].orEmpty().mapIndexed { i, f -> "${e.key}w$i" to f } }

    /**
     * A fact on the wall: which, from when (seconds into the trip) and for how long. [station] = the
     * laboratory's mechanism it is about ([LabTour]: its words go on that station's wall), -1 = the wall ahead.
     */
    class Shown(val fact: Fact, val atS: Double, val lenS: Double, val round: Long, val index: Int, val station: Int = -1, val id: String = "") {
        /** About how long the narrator takes: he is in no hurry. */
        val saidS: Double get() = 1.0 + fact.ro.length / 12.0
    }

    /** One fact a slot, this long; the first starts this long after the arrival (the title and the narrator's welcome first). */
    const val SLOT_S = 58.0
    const val FIRST_S = 26.0

    /** How long [text] stays up: time to read it slowly, twice. */
    fun lenS(text: String): Double = (text.length / 11.0 + 3.0).coerceIn(9.0, 17.0)

    /** The facts shown between [fromS] and [toS] seconds into [trip] (in its world, after the arrival); [seed] = the scene's. */
    fun between(trip: TimeMachine.Trip, seed: Long, lang: String, fromS: Double, toS: Double): List<Shown> {
        val era = TimeMachine.ERAS[trip.to]
        if (era == TimeMachine.Era.LAB) return LabTour.between(trip, fromS, toS)
        val start = trip.arriveS + FIRST_S
        if (toS < start) return emptyList()
        val mix = seed xor trip.startMs
        val out = ArrayList<Shown>()
        val pool = POOL.getValue(era)
        val order = Told.order("${trip.startMs}/${era.key}", pool.map { it.first }, mix)
        var k = 0L; var told = 0
        while (true) {
            // somewhere in the first part of its slot: the gaps between facts are never the same
            val at = start + k * SLOT_S + (if (k == 0L) 0.0 else 22.0 * Rnd.unit(mix, 901L, k))
            if (at > toS) break
            val i = order[told % pool.size]
            val (id, fact) = pool[i]
            val len = lenS(fact.text(lang))
            if (!busy(era, at - trip.arriveS, len)) {
                if (at + len > fromS) out += Shown(fact, at, len, (told / pool.size).toLong(), i, id = id)
                told++
            }
            k++
        }
        return out
    }

    /** A fact [sinceS] after the arrival, [len] long, would come into the world's own mystery ([Prowl], `film/Mystery`): not then. */
    private fun busy(era: TimeMachine.Era, sinceS: Double, len: Double): Boolean {
        val (first, every, lasts) = if (era == TimeMachine.Era.DINOSAURS) Triple(Prowl.AFTER_S, Prowl.EVERY_S, 86.0)
            else Triple(io.github.bogdanr.polyorama.core.timemachine.film.Mystery.AFTER_S, io.github.bogdanr.polyorama.core.timemachine.film.Mystery.EVERY_S, 66.0)
        val a = sinceS - first
        val k = maxOf(0.0, floor((a + len + 6) / every))
        return a < k * every + lasts && a + len > k * every - 6
    }

    /** The fact up at [s] seconds into [trip], or null. */
    fun at(trip: TimeMachine.Trip, seed: Long, lang: String, s: Double): Shown? =
        between(trip, seed, lang, s, s).firstOrNull { s >= it.atS && s < it.atS + it.lenS }
}
