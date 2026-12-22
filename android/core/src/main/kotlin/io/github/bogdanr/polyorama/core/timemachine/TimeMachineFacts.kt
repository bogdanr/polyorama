package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.scene.Rnd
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
    class Fact(val ro: String, val en: String) {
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
        val n = BY_ERA.getValue(era).size
        val round = Math.floorDiv(k, n.toLong())
        val order = (0 until n).sortedBy { Rnd.unit(seed, 900L + round, it.toLong()) }.toMutableList()
        // a round never opens with the fact the last one ended on
        if (round > 0) {
            val prev = (0 until n).sortedBy { Rnd.unit(seed, 900L + round - 1, it.toLong()) }.last()
            if (order[0] == prev) { order[0] = order[1]; order[1] = prev }
        }
        return order[Math.floorMod(k, n.toLong()).toInt()] to round
    }

    /** The facts shown between [fromS] and [toS] seconds into [trip] (in its world, after the arrival); [seed] = the scene's. */
    fun between(trip: TimeMachine.Trip, seed: Long, lang: String, fromS: Double, toS: Double, mechanism: Int = 0): List<Shown> {
        val era = TimeMachine.ERAS[trip.to]
        if (era == TimeMachine.Era.LAB) return LabTour.between(trip, mechanism, fromS, toS)
        if (era in TimeMachineScript.MYSTERIES) return emptyList()
        val start = trip.arriveS + FIRST_S
        if (toS < start) return emptyList()
        val mix = seed xor trip.startMs
        val out = ArrayList<Shown>()
        var k = maxOf(0L, floor((fromS - start) / SLOT_S).toLong() - 1)
        while (true) {
            // somewhere in the first part of its slot: the gaps between facts are never the same
            val at = start + k * SLOT_S + (if (k == 0L) 0.0 else 22.0 * Rnd.unit(mix, 901L, k))
            if (at > toS) break
            val (i, round) = nth(era, mix, k)
            val fact = BY_ERA.getValue(era)[i]
            val len = lenS(fact.text(lang))
            if (at + len > fromS) out += Shown(fact, at, len, round, i)
            k++
        }
        return out
    }

    /** The fact up at [s] seconds into [trip], or null. */
    fun at(trip: TimeMachine.Trip, seed: Long, lang: String, s: Double, mechanism: Int = 0): Shown? =
        between(trip, seed, lang, s, s, mechanism).firstOrNull { s >= it.atS && s < it.atS + it.lenS }

    /** Every fact's words in [lang] (the narrator records them ahead). */
    fun all(lang: String): List<String> = BY_ERA.filterKeys { it !in TimeMachineScript.MYSTERIES }.values.flatten().map { it.text(lang) }
}
