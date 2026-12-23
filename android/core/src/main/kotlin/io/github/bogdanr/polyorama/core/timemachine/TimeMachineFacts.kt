package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.scene.Rnd
import io.github.bogdanr.polyorama.core.timemachine.art.World
import kotlin.math.floor

/**
 * What the children learn in each world (owner 2026-11-27: "Pe peretele principal trebuie să ne
 * învețe ceva ... minim 10 chestii [pe eră], dar nu ca un puhoi de informație: relaxat și aleator
 * ... potrivit pentru copiii de 10-11 ani, ca să nu se sperie și să vrea să învețe").
 *
 * Twelve true things per world, short enough to read from across the room in two or three lines,
 * said by the narrator and shown on the wall ahead. One comes about every minute (a slot of
 * [SLOT_S], somewhere in its first part), in an order shuffled anew for every round, so a visit is
 * never the same twice; all f(seed, trip, time) like the rest of the scene.
 */
object TimeMachineFacts {
    /** [of] = told only while that guest comes ([io.github.bogdanr.polyorama.core.timemachine.art.Visitor.about]). */
    class Fact(val ro: String, val en: String, val of: String = "") {
        fun text(lang: String) = if (lang == "ro") ro else en
    }

    private fun f(ro: String, en: String) = Fact(ro, en)
    private fun of(who: String, ro: String, en: String) = Fact(ro, en, who)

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
        ),
        TimeMachine.Era.ICE to listOf(
            of("mammoth", "Uite, o mamă mamut cu puiul ei! Blana lungă de aproape un metru îi ține de cald chiar și pe viscol.",
                "Look, a mother mammoth with her calf! Fur almost a metre long keeps them warm even in a blizzard."),
            of("mammoth", "Mamuții mergeau în turmă, după cea mai bătrână femelă. Ea ținea minte unde e iarba bună.",
                "Mammoths walked in herds led by the oldest female. She remembered where the good grass was."),
            of("mammoth", "Colții unui mamut puteau fi lungi de patru metri. Cu ei dădea zăpada la o parte, ca să găsească iarbă.",
                "A mammoth's tusks could be four metres long. It swept the snow aside with them to find grass."),
            f("Un mamut mânca până la 180 de kilograme de iarbă pe zi. Cât greutatea a doi oameni mari!",
                "A mammoth could eat up to 180 kilograms of grass a day. That is the weight of two grown men!"),
            f("Chiar acum, peste nordul Europei stă gheață groasă de peste un kilometru. Ar acoperi orice zgârie-nori!",
                "Right now the north of Europe lies under ice over a kilometre thick. It would bury any skyscraper!"),
            f("Atâta apă e prinsă în gheață, încât marea e cu 120 de metri mai jos. Din Asia până în America se merge pe jos!",
                "So much water is locked in the ice that the sea is 120 metres lower. You can walk from Asia to America!"),
            f("În peșteri, la lumina focului, cineva își punea palma pe stâncă și sufla vopsea în jurul ei. Palmele se văd și azi.",
                "In caves, by firelight, someone put a hand on the rock and blew paint around it. Those hands are still there today."),
            f("Cel mai vechi flaut găsit are peste 40.000 de ani. E făcut din osul unei aripi de pasăre.",
                "The oldest flute ever found is over 40,000 years old. It was made from the wing bone of a bird."),
            f("Câinii sunt cei mai vechi prieteni ai noștri. În epoca de gheață, câțiva lupi au ales să stea lângă foc, cu oamenii.",
                "Dogs are our oldest friends. In the ice age, a few wolves chose to stay by the fire, with people."),
            f("Acul de cusut e mai vechi decât roata! Oamenii ghețurilor îl făceau din os și își coseau haine din blană.",
                "The sewing needle is older than the wheel! Ice age people made theirs of bone, to sew clothes from fur."),
            f("Rinocerul lânos avea și el blană, și un corn cât un copil de înalt.",
                "The woolly rhinoceros had fur too, and a horn as tall as a child."),
            f("Ultimii mamuți au trăit pe o insulă din nord, când piramidele Egiptului erau deja ridicate.",
                "The last mammoths lived on an island in the far north when the pyramids of Egypt were already standing."),
            f("Luminile de pe cer sunt aurora boreală: vântul Soarelui atinge aerul de foarte sus și îl face să strălucească.",
                "The lights in the sky are the aurora: the wind of the Sun touches the air high above and makes it glow."),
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
            of("aurochs", "Un bour! Taurul acesta sălbatic era înalt cât un om mare. Vacile de azi se trag din bouri.",
                "An aurochs! This wild bull stood as tall as a grown man. Today's cows come from the aurochs."),
            of("aurochs", "Capul de pe vechea stemă a Moldovei e al unui bour ca acesta. Se zice că Dragoș Vodă l-a vânat.",
                "The head on the old coat of arms of Moldavia is an aurochs like this. They say Prince Dragoș hunted it."),
            of("aurochs", "Ultimul bour a trăit acum 400 de ani, într-o pădure din Polonia, păzit de oamenii regelui.",
                "The last aurochs lived 400 years ago in a forest in Poland, guarded by the king's men."),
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
        ),
        TimeMachine.Era.EGYPT to listOf(
            of("barge", "Vine barca faraonului! Una adevărată, lungă de 43 de metri, a fost găsită îngropată lângă Marea Piramidă.",
                "Here comes the pharaoh's barge! A real one, 43 metres long, was found buried beside the Great Pyramid."),
            of("barge", "Egiptenii credeau că și Soarele are o barcă: ziua plutește cu ea pe cer, iar noaptea pe sub pământ.",
                "The Egyptians believed the Sun had a boat too: by day it sailed across the sky, by night under the earth."),
            of("donkey", "Măgarii cărau totul: grâne, apă, ulcioare. Cămilele au ajuns în Egipt mult mai târziu.",
                "Donkeys carried everything: grain, water, jars. Camels came to Egypt much later."),
            of("donkey", "Primii măgari au fost îmblânziți chiar în Africa, acum vreo șapte mii de ani.",
                "The first donkeys were tamed right here in Africa, about seven thousand years ago."),
            f("Marea Piramidă a rămas cea mai înaltă construcție din lume timp de aproape 4000 de ani.",
                "The Great Pyramid stayed the tallest building in the world for almost 4,000 years."),
            f("Piramida are peste două milioane de blocuri de piatră. Dacă ai pune unul pe minut, ți-ar lua patru ani, zi și noapte.",
                "The pyramid has over two million stone blocks. Placing one a minute would take you four years, day and night."),
            f("Piramidele nu le-au ridicat sclavii, ci muncitori plătiți cu pâine, ceapă și bere. Aveau și doctor!",
                "The pyramids were not built by slaves but by workers paid in bread, onions and beer. They even had a doctor!"),
            f("Când era nouă, piramida era îmbrăcată în piatră albă și strălucea în soare de o vedeai de departe.",
                "When it was new, the pyramid was covered in white stone and shone in the sun so you saw it from far away."),
            f("Hieroglifele sunt desene care se citesc. O bufniță înseamnă sunetul M, iar o gură, sunetul R.",
                "Hieroglyphs are pictures you can read. An owl stands for the sound M, and a mouth for the sound R."),
            f("Egiptenii scriau pe papirus, un fel de hârtie făcută din trestia de pe malul Nilului.",
                "The Egyptians wrote on papyrus, a kind of paper made from the reeds along the Nile."),
            f("În fiecare vară, Nilul ieșea din albie și lăsa în urmă pământ negru și roditor. Fără el, aici ar fi numai nisip.",
                "Every summer the Nile flooded and left rich black soil behind. Without it, there would be only sand here."),
            f("Pisicile erau iubite în Egipt. Când murea pisica, toată familia își rădea sprâncenele, de supărare.",
                "Cats were loved in Egypt. When the cat died, the whole family shaved off their eyebrows in grief."),
            f("Anul egiptenilor avea 365 de zile, ca al nostru. Ultimele cinci erau sărbătoare.",
                "The Egyptian year had 365 days, like ours. The last five were all holidays."),
            f("Sfinxul, cu corp de leu și cap de om, a fost cioplit dintr-o singură stâncă uriașă.",
                "The Sphinx, with a lion's body and a human head, was carved from one enormous rock."),
            f("Copiii din Egipt aveau mingi, păpuși și un joc de masă, Senet, pe care îl jucau și faraonii.",
                "Children in Egypt had balls, dolls and a board game, Senet, which the pharaohs played too."),
        ),
        TimeMachine.Era.CASTLE to listOf(
            of("dragon", "Dragoni n-au existat... dar povestea lor, da. Poate s-a născut când cineva a găsit în pământ oase de dinozaur.",
                "There were never any dragons... but the story is real. Maybe it began when someone dug up dinosaur bones."),
            of("dragon", "Pe hărțile vechi, acolo unde nu mai fusese nimeni, desenatorii puneau monștri și balauri.",
                "On old maps, in the places where nobody had ever been, the map makers drew monsters and dragons."),
            of("knight", "Vin cavalerii! Fiecare avea semnul lui pe scut, ca să fie recunoscut când avea coiful pe cap.",
                "Here come the knights! Each had his own sign on his shield, so he was known with his helmet on."),
            of("knight", "O armură cântărea cam 25 de kilograme, iar un cavaler putea totuși să alerge în ea și să urce pe cal.",
                "A suit of armour weighed about 25 kilograms, and a knight could still run in it and climb onto a horse."),
            of("knight", "Drumul spre cavaler începea la șapte ani, ca paj. Abia după vreo paisprezece ani primeai sabia.",
                "The road to knighthood began at seven, as a page. Only some fourteen years later did you get your sword."),
            f("Zidurile unui castel puteau fi groase de trei metri: cât o cameră întreagă!",
                "A castle's walls could be three metres thick: as wide as a whole room!"),
            f("Seara, podul castelului se ridica peste șanțul cu apă. Cine întârzia dormea afară.",
                "In the evening the castle's bridge was raised over the moat. If you were late, you slept outside."),
            f("Cărțile se scriau de mână. Pentru una singură trebuia uneori un an, așa că erau legate cu lanțuri, să nu fie furate.",
                "Books were written by hand. One could take a year, so some were kept on chains to stop thieves."),
            f("Furculițe nu prea existau. La masă mâncai cu cuțitul, cu lingura și cu degetele.",
                "There were hardly any forks. At the table you ate with a knife, a spoon and your fingers."),
            f("Ceasuri nu aveai acasă. Clopotele bisericii îți spuneau când să te trezești și când să te culci.",
                "Nobody had a clock at home. The church bells told you when to get up and when to go to bed."),
            f("Nimeni din Europa nu gustase încă o roșie, un cartof sau ciocolată. Toate au venit mai târziu, din America.",
                "Nobody in Europe had tasted a tomato, a potato or chocolate yet. They all came later, from America."),
            f("Chiar pe atunci, Țara Românească abia se născuse. Primul ei domnitor a fost Basarab.",
                "At this very time Wallachia, in today's Romania, had only just been born. Its first prince was Basarab."),
            f("Scările din turnuri se răsucesc. Cine urca să atace avea perete chiar în dreapta, unde ținea sabia.",
                "The stairs in towers wind round. Whoever climbed up to attack had the wall on the right, by the sword arm."),
            f("Nobilii vânau cu șoimi. Pasărea zbura liberă și se întorcea singură pe mâna lor.",
                "Nobles hunted with falcons. The bird flew free and came back to their hand by itself."),
            f("Moara făcea făină cu puterea apei sau a vântului: primele mașini fără mușchi și fără motor.",
                "The mill ground flour with the power of water or wind: machines with no muscles and no engine."),
        ),
        TimeMachine.Era.INTERWAR to listOf(
            of("cab", "Vine o birjă! Era taxiul de atunci. Birjarii purtau haine lungi de catifea și erau mândri de caii lor.",
                "Here comes a cab! It was the taxi of its day. The drivers wore long velvet coats and were proud of their horses."),
            of("cab", "Duminica, bucureștenii ieșeau cu trăsura la Șosea, ca să se plimbe, să vadă și să fie văzuți.",
                "On Sundays, people in Bucharest took a carriage to the Chaussée, to ride, to see and to be seen."),
            of("plane", "Ce looping! Piloții zburau atunci cu capul afară, în vânt, cu ochelari și căciulă de piele.",
                "What a loop! Pilots flew with their heads out in the wind, in goggles and a leather cap."),
            of("plane", "În 1932, Smaranda Brăescu a sărit cu parașuta de la peste 7000 de metri: record mondial!",
                "In 1932 Smaranda Brăescu of Romania jumped with a parachute from over 7,000 metres: a world record!"),
            f("Bucureștiului i se spunea „Micul Paris”, pentru bulevardele, cafenelele și casele lui elegante.",
                "Bucharest was called \"Little Paris\" for its boulevards, its cafés and its elegant houses."),
            f("Arcul de Triumf a fost la început din lemn și ghips. Cel din piatră, de azi, e gata din 1936.",
                "The Arch of Triumph was first made of wood and plaster. Today's, in stone, was finished in 1936."),
            f("La telefon îți răspundea întâi o domnișoară. Ea lega firele, cu mâna, ca să poți vorbi cu cine voiai.",
                "When you made a phone call, a young lady answered first. She joined the wires by hand to put you through."),
            f("Radioul românesc a vorbit prima dată în 1928: „Alo, alo, aici Radio București!”. Toată familia se aduna să asculte.",
                "Romanian radio first spoke in 1928: \"Hello, hello, this is Radio Bucharest!\" The whole family came to listen."),
            f("Tot în 1928 s-a născut Mickey Mouse. Vocea i-a făcut-o chiar Walt Disney.",
                "Mickey Mouse was born in 1928 too. His voice was Walt Disney himself."),
            f("În 1928, un doctor a plecat în vacanță și a uitat o farfurioară murdară. În ea a găsit penicilina, care vindecă infecții.",
                "In 1928 a doctor went on holiday and left a dirty dish. In it he found penicillin, which cures infections."),
            f("Lacul Herăstrău a fost o mlaștină cu țânțari. În anii '30 oamenii au făcut din ea un lac și un parc.",
                "Herăstrău Lake was once a marsh full of mosquitoes. In the 1930s people turned it into a lake and a park."),
            f("Casele din Muzeul Satului sunt adevărate: au fost aduse din toată țara, bucată cu bucată, cu trenul.",
                "The houses in Bucharest's Village Museum are real: they came from all over the country, piece by piece, by train."),
            f("Televizor nu avea nimeni acasă. Filmele se vedeau la cinema, iar multe erau încă mute.",
                "Nobody had a television at home. You saw films at the cinema, and many were still silent."),
            f("În 1930, o fetiță de 11 ani din Anglia, Venetia, a dat numele planetei Pluto.",
                "In 1930 an eleven-year-old girl in England, Venetia, gave the planet Pluto its name."),
        ),
        TimeMachine.Era.HOME to listOf(
            of("dog", "Un câine miroase de mii de ori mai bine decât noi. Așa află cine a trecut pe aici și când.",
                "A dog can smell thousands of times better than we can. That is how it knows who came by, and when."),
            of("dog", "Când un câine și omul lui se privesc în ochi, amândoi se simt mai bine. Au măsurat cercetătorii!",
                "When a dog and its person look into each other's eyes, both feel better. Scientists have measured it!"),
            of("dog", "Și câinii visează. De aceea, uneori, dau din lăbuțe în somn, de parcă ar alerga.",
                "Dogs dream too. That is why they sometimes move their paws in their sleep, as if they were running."),
            f("Ai fost departe! Dar cel mai bun loc din tot timpul e cel în care te așteaptă cineva.",
                "You have been far away! But the best place in all of time is where someone is waiting for you."),
            f("Bucureștiul își are numele, spune povestea, de la un cioban: Bucur.",
                "Bucharest, the story says, got its name from a shepherd called Bucur."),
            f("Palatul Parlamentului e cea mai grea clădire din lume. Sub ea sunt mai multe etaje ascunse.",
                "Bucharest's Palace of the Parliament is the heaviest building in the world. Several floors are hidden under it."),
            f("Sub oraș, metroul face în fiecare zi mii de kilometri fără să vadă soarele.",
                "Under the city, the metro travels thousands of kilometres every day without seeing the sun."),
            f("Ateneul Român a fost făcut și cu banii oamenilor de rând: „Dați un leu pentru Ateneu!”",
                "The Romanian Athenaeum was built partly with small gifts: \"Give one leu for the Athenaeum!\""),
            f("Lumina Soarelui are nevoie de opt minute până la noi. Vezi Soarele așa cum era acum opt minute!",
                "Sunlight needs eight minutes to reach us. You see the Sun as it was eight minutes ago!"),
            f("Când te uiți la stele, privești în trecut: lumina unora a pornit înainte să te naști.",
                "When you look at the stars, you look into the past: some of their light set off before you were born."),
            f("Luna se îndepărtează de noi cu aproape patru centimetri pe an: cam cât îți cresc unghiile.",
                "The Moon moves away from us by almost four centimetres a year: about as fast as your nails grow."),
            f("Prima „stea” care se aprinde seara e adesea o planetă: Venus.",
                "The first \"star\" that lights up in the evening is often a planet: Venus."),
            f("Inima ta bate de aproape o sută de mii de ori pe zi, fără să-i spui tu nimic.",
                "Your heart beats almost a hundred thousand times a day, without you telling it to."),
            f("Stația Spațială înconjoară Pământul de 16 ori pe zi. Uneori o vezi: o stea care merge drept și nu clipește.",
                "The Space Station circles the Earth 16 times a day. Sometimes you can see it: a star that moves and never blinks."),
        ),
        TimeMachine.Era.FUTURE to listOf(
            of("robot", "Un robot grădinar, pe o singură bilă! Roboți care își țin echilibrul așa există deja, în laboratoare.",
                "A robot gardener, on a single ball! Robots that balance like this already exist, in laboratories."),
            of("robot", "Un robot nu știe singur ce e bine. Cineva trebuie să-l învețe. Poate chiar tu.",
                "A robot does not know by itself what is good. Someone has to teach it. Maybe you."),
            f("Nimeni nu știe cum va arăta viitorul. Asta e partea frumoasă: îl facem noi.",
                "No one knows what the future will look like. That is the beautiful part: we get to make it."),
            f("Până în 2150 mai sunt vreo cinci generații. Poate că pe aici se plimbă nepoții nepoților tăi.",
                "It is about five generations to 2150. Perhaps your grandchildren's grandchildren are out walking here."),
            f("Oamenii învață să aprindă pe Pământ focul din stele. Se numește fuziune și ar da lumină unui oraș întreg.",
                "People are learning to light the fire of the stars on Earth. It is called fusion, and it could light a whole city."),
            f("Azi, drumul până pe Marte ar dura vreo șapte luni. Cu motoare noi, poate doar câteva săptămâni.",
                "Today a trip to Mars would take about seven months. With new engines, perhaps only a few weeks."),
            f("Într-o singură oră, Soarele trimite pe Pământ cam câtă energie folosește toată omenirea într-un an.",
                "In a single hour the Sun sends the Earth about as much energy as all of humanity uses in a year."),
            f("Lumina celei mai apropiate stele face patru ani până la noi. O rachetă de azi ar face zeci de mii.",
                "Light from the nearest star takes four years to reach us. A rocket of today would take tens of thousands."),
            f("Plantele pot crește și fără pământ, cu rădăcinile în apă. Pe stația spațială au crescut deja salată și flori.",
                "Plants can grow without soil, with their roots in water. Lettuce and flowers have already grown in space."),
            f("Liftul spațial e o idee veche de peste o sută de ani: un cablu de aici până dincolo de cer.",
                "The space elevator is an idea over a hundred years old: a cable from here to beyond the sky."),
            f("Un inel în jurul Pământului e doar o idee. Dar Saturn chiar are inele, din gheață și praf.",
                "A ring around the Earth is only an idea. But Saturn really has rings, made of ice and dust."),
            f("Telescoapele de azi văd galaxii a căror lumină a pornit înainte să existe Pământul.",
                "Today's telescopes see galaxies whose light set off before the Earth existed."),
            f("Un copac mare răcorește strada cât câteva aparate de aer condiționat. De aceea orașul acesta e o grădină.",
                "A big tree cools a street as much as several air conditioners. That is why this city is a garden."),
        ),
        // the laboratory teaches by its tour ([LabTour]): a lesson of three steps at each mechanism
        TimeMachine.Era.LAB to LabTour.LESSONS,
    )

    /**
     * A fact on the wall: which, from when (seconds into the trip) and for how long. [station] = the
     * laboratory's mechanism it is about ([LabTour]: its words go on that station's wall), -1 = the wall ahead.
     */
    class Shown(val fact: Fact, val atS: Double, val lenS: Double, val round: Long, val index: Int, val station: Int = -1)

    /** One fact a slot, this long; the first starts this long after the arrival (the title and the narrator's welcome first). */
    const val SLOT_S = 58.0
    const val FIRST_S = 26.0

    /** How long [text] stays up: time to read it slowly, twice. */
    fun lenS(text: String): Double = (text.length / 11.0 + 3.0).coerceIn(9.0, 17.0)

    /** The [k]-th fact of [era]'s rounds: each round of all of them in its own shuffled order (seeded). */
    private fun nth(era: TimeMachine.Era, seed: Long, k: Long): Pair<Int, Long> {
        // those of the guests wait for their guest
        val all = BY_ERA.getValue(era).withIndex().filter { it.value.of.isEmpty() }.map { it.index }
        val n = all.size
        val round = Math.floorDiv(k, n.toLong())
        val order = all.sortedBy { Rnd.unit(seed, 900L + round, it.toLong()) }.toMutableList()
        // a round never opens with the fact the last one ended on
        if (round > 0) {
            val prev = all.sortedBy { Rnd.unit(seed, 900L + round - 1, it.toLong()) }.last()
            if (order[0] == prev) { order[0] = order[1]; order[1] = prev }
        }
        return order[Math.floorMod(k, n.toLong()).toInt()] to round
    }

    /** The facts shown between [fromS] and [toS] seconds into [trip] (in its world, after the arrival); [seed] = the scene's. */
    fun between(trip: TimeMachine.Trip, seed: Long, lang: String, fromS: Double, toS: Double): List<Shown> {
        val era = TimeMachine.ERAS[trip.to]
        if (era == TimeMachine.Era.LAB) return LabTour.between(trip, fromS, toS)
        if (era in TimeMachineScript.MYSTERIES) return emptyList()
        val start = trip.arriveS + FIRST_S
        if (toS < start) return emptyList()
        val mix = seed xor trip.startMs
        val out = ArrayList<Shown>()
        val guests = World.of(era).visitors.filter { it.about.isNotEmpty() }
        val told = guests.map { g -> BY_ERA.getValue(era).withIndex().filter { it.value.of == g.about } }
        /** What is told of guest [g] at its [v]-th visit: each of its facts once, then as many visits without a word (nobody likes to hear a thing twice). */
        fun tale(g: Int, v: Long): Shown? {
            val n = told[g].size.toLong()
            if (n == 0L || v < 0 || v / n % 2 != 0L) return null
            val (i, fact) = told[g][(v % n).toInt()]
            return Shown(fact, trip.arriveS + guests[g].at + v * guests[g].every + guests[g].tellS, lenS(fact.text(lang)), v, i)
        }
        fun visitAt(g: Int, s: Double) = floor((s - trip.arriveS - guests[g].at - guests[g].tellS) / guests[g].every).toLong()
        for (g in guests.indices) for (v in visitAt(g, fromS)..visitAt(g, toS)) tale(g, v)?.let { if (it.atS + it.lenS > fromS && it.atS <= toS) out += it }
        /** A guest is being told of around then: the other facts keep out of its way. */
        fun taken(at: Double, len: Double) = guests.indices.any { g -> (visitAt(g, at)..visitAt(g, at) + 1).any { v -> tale(g, v)?.let { at < it.atS + it.lenS + 14 && at + len + 14 > it.atS } == true } }
        var slot = 0L; var k = 0L
        while (true) {
            // somewhere in the first part of its slot: the gaps between facts are never the same
            val at = start + slot * SLOT_S + (if (slot == 0L) 0.0 else 22.0 * Rnd.unit(mix, 901L, slot))
            slot++
            if (at > toS) break
            if (taken(at, 13.0)) continue
            if (at + 17.0 > fromS) {
                val (i, round) = nth(era, mix, k)
                val fact = BY_ERA.getValue(era)[i]
                val len = lenS(fact.text(lang))
                if (at + len > fromS) out += Shown(fact, at, len, round, i)
            }
            k++
        }
        return out.sortedBy { it.atS }
    }

    /** The fact up at [s] seconds into [trip], or null. */
    fun at(trip: TimeMachine.Trip, seed: Long, lang: String, s: Double): Shown? =
        between(trip, seed, lang, s, s).firstOrNull { s >= it.atS && s < it.atS + it.lenS }

    /** Every fact's words in [lang] (the narrator records them ahead). */
    fun all(lang: String): List<String> = BY_ERA.filterKeys { it !in TimeMachineScript.MYSTERIES }.values.flatten().map { it.text(lang) }
}
