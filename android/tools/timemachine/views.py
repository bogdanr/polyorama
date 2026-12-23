"""The time machine's views (plan time-machine v3): what each picture of each era shows. Used by plates.py.

v = the prompt's own part; 0 = straight ahead, 1..7 = round the room, U = looking straight up (a ceiling projector)."""

COMMON = (
    "A full-bleed 16:9 photograph from the set of a big-budget live-action adventure film: photorealistic, wide lens, extremely detailed, natural "
    "materials, volumetric light, brightly exposed. {world} "
    "Seen from low down, one metre above the ground. The scene fills the frame from the top edge to the bottom edge and nearly from side to "
    "side; only a THIN margin at the far left and far right (about 6 percent of the width each) and a thin lowest strip hold very near, completely "
    "black silhouettes ({frame}); nothing black stands in the middle. "
    "DEPTH in clearly separate planes: a few near black silhouettes, a detailed middle ground, a luminous far background. "
    "LIGHT: {light}. High-key night: the light is strong and generous, the main subject and the background are brightly and clearly lit with real "
    "white highlights, as if exposed two stops brighter than usual; avoid murky dark grey: things are either clearly lit or truly black silhouettes. "
    "Rich natural colour. "
    "NO letterbox, NO black bars, NO border, no screen, no room around it. "
    "No people, no animals, no creatures unless named here, no modern objects unless named, no film equipment, no text, no letters, no numbers, no logo, no watermark. "
    "THE VIEW: "
)
UP = ("A full-bleed 16:9 photograph from the set of a big-budget live-action adventure film, photorealistic, brightly exposed, extremely detailed: THE VIEW IS STRAIGHT UP, "
      "vertical, a normal rectilinear lens, not a fisheye, the zenith in the middle of the frame, everything tall converges towards the middle. {world} The edges of the frame melt into pure "
      "black. LIGHT: {light}. Everything is either brightly lit or truly black. NO letterbox, NO border. "
      "No people, no animals, no text, no watermark. THE VIEW: ")

ERAS = {
 "dinosaurs": dict(
  world="Late Cretaceous forest at night, 66 million years ago, wild, wet, immense.",
  frame="huge fern fronds, a mossy root, a trunk",
  light="cold blue-white moonlit mist glowing behind the forest, a few small turquoise and violet glowing fungi, warm fireflies",
  v={
   "0": "a still black forest pool in a clearing; beyond it a wide empty gap between two colossal redwood trunks whose tops leave the frame, the gap filled with bright glowing mist; small turquoise glowing mushrooms at the water's edge; the mist and the trunks mirrored in the pool.",
   "1": "through a wide gap in the trees a great volcano erupts far away, glowing orange lava fountains and rivers, its lit ash cloud filling the sky; a river of luminous mist in the valley below; the near forest is black against the orange. The dominant light here is the volcano's fire.",
   "2": "a natural tunnel under giant tree ferns, their fronds lit from behind; at its far end bright blue mist; the ground strewn with softly glowing turquoise fungi and wet moss.",
   "3": "a tall thin waterfall drops from a mossy cliff into a dark basin, spray glowing white-blue in the moonlight, wet black rocks, hanging lianas, ferns.",
   "4": "a colossal fallen hollow tree lies across the forest, its round dark mouth facing us, moss and glowing fungi on its bark; in front of it a big nest of earth and leaves with a clutch of large pale eggs, softly lit by the moon; bright mist behind.",
   "5": "one single continuous wide landscape seen from a hilltop at the forest's edge: a vast open river plain from the left edge to the right edge under a brilliant starry sky with the Milky Way, layers of low bright mist, distant mesas, the wide river shining like silver.",
   "6": "a flooded swamp with tall bare dead trees and knotted roots standing in mirror-still water, bright turquoise mist behind them, lily pads, a few fireflies.",
   "7": "an ancient natural stone arch overgrown with moss and hanging roots, seen from below; through the arch a bright misty clearing with one giant tree in a shaft of moonlight.",
   "U": "the crowns of giant redwoods and tree ferns far above in a ring, black against a brilliant starry sky with the Milky Way and a little glowing mist."}),
 "ice": dict(
  world="The ice age, 20,000 years ago, a deep winter night in a frozen wild land.",
  frame="walls of dark ice, a snowy rock, a black spruce branch",
  light="green and violet aurora filling the sky and glowing through translucent blue ice, starlight on snow",
  v={
   "0": "from inside an ice cave: its wide jagged mouth of glowing blue ice opens on a broad snowy valley with a frozen river, far white mountains and an enormous bright green aurora in a starry sky.",
   "1": "inside a glacier cave with a rough snowy floor: a huge wall of clear glowing turquoise ice, natural, cracked and full of bubbles, lit from within, no sky; deep inside it, blurred, the frozen dark silhouette of a gigantic woolly mammoth with great curved tusks, whole and sleeping.",
   "2": "a vast frozen lake of clear black-blue ice reaching to the horizon, white cracks running through it, a wide area in the middle glowing pale turquoise from below as if light were under the ice; aurora above and mirrored in it.",
   "3": "deep inside a glacier: a winding tunnel of scalloped, luminous sapphire ice that bends away, bright light pouring from behind the bend, a frozen stream on its floor, no sky, nobody there.",
   "4": "a dome-shaped hut built of great mammoth tusks and bones covered with hides, warm firelight pouring out of its entrance and through its gaps on the blue snow, smoke rising, aurora above. No people.",
   "5": "a snow-laden spruce forest at night, a wide white path between the trees leading to a bright snowy clearing in moonlight, sparkling frost in the air.",
   "6": "a high rock cliff with a frozen waterfall across the whole width, gigantic organ pipes of blue-white ice hanging from a cliff, glowing from behind, ice blocks at its foot.",
   "7": "high on a mountain pass, a great free-standing arch of wind-carved ice and rock against the open sky, seen from a distance of thirty steps, behind it an endless crevassed glacier under violet and green aurora and a bright half moon.",
   "U": "a round opening in the roof of an ice cave far above, rimmed with long glowing blue icicles; through it a starry sky with a bright green aurora."}),
 "stone": dict(
  world="The Stone Age, 10,000 years ago, at night, people have just left and nobody is in sight.",
  frame="dark cave rock, a hanging hide, a boulder",
  light="strong warm orange firelight on rock from a hidden campfire, cool blue moonlight outside",
  v={
   "0": "from inside a big cave: a campfire burns on the floor in the middle, its flames bright; beyond it the wide cave mouth opens on a moonlit valley with a shining lake, forests and stars.",
   "1": "close in front of a great cave wall that fills the whole frame, covered with magnificent prehistoric paintings of bison, wild horses, aurochs and deer in ochre, red and black like Lascaux, brightly lit by warm firelight from below; no cave mouth, no sky.",
   "2": "close in front of a pale cave wall that fills the whole frame, covered with dozens of ancient human hand stencils in red and ochre pigment, warm firelight, a stone lamp burning on a ledge.",
   "3": "a deep cavern with tall stalactites and stalagmites round a perfectly still emerald pool, a shaft of blue moonlight falling through a crack onto the water.",
   "4": "a junction of three low cave passages, their mouths pure black, the rock between them lit orange by a small torch stuck in the ground, some old bones and flint tools on the ground.",
   "5": "a circle of tall carved T-shaped limestone pillars with reliefs of animals, like Goebekli Tepe when new, on a hilltop, small fires burning at their feet, brilliant stars and Milky Way above.",
   "6": "a village of small thatched huts on wooden stilts over a mountain lake, warm firelight in their doorways mirrored in the calm water, dugout canoes, blue mist and mountains behind.",
   "7": "outdoors under the stars, a camp in a birch wood by a steep cliff: round tents of hides on wooden poles, hides stretched on wooden frames, spears, baskets, a drying rack, a bed of furs, glowing embers in a stone ring lighting all of it warm orange.",
   "U": "the high vault of a cave, warm flickering firelight from below on rough rock painted with a few red animals, a hole in the middle with stars."}),
 "egypt": dict(
  world="Ancient Egypt, 2560 BC, night, everything newly built, monumental and pristine.",
  frame="the dark edge of a stone column, a palm trunk, a dark potted palm",
  light="bright moonlight on smooth white limestone and warm golden torch and oil-lamp light",
  v={
   "0": "the brand-new Great Pyramid, cased in smooth gleaming white limestone with a shining golden capstone, under a brilliant starry sky; a long straight causeway lined with burning torches leads to it from us, mirrored in long calm pools.",
   "1": "inside a temple: an avenue of colossal painted columns with lotus capitals, carved reliefs in fresh colours, lit warm by rows of oil lamps and torches, a glowing doorway at the far end.",
   "2": "the Nile at night with tall papyrus and date palms, two moored wooden reed boats with small lanterns, a wide silver road of moonlight on the water, white temples on the far bank.",
   "3": "a closed underground royal chamber with a painted ceiling, no sky, full of golden treasure: gilded chests, a golden chariot, statues, jars, a golden throne, all glittering in the light of oil lamps.",
   "4": "a windowless underground stone hall, no sky, seen straight from the front, perfectly symmetrical: exactly in the middle of its back wall one huge closed rectangular stone door, taller than wide, covered in carved reliefs, clearly set apart by a thin dark gap round it; a great black statue of a lying jackal with golden ears and collar at each side of it and a burning torch on the wall at each side.",
   "5": "the newly carved Great Sphinx, painted, seen from low in front between its paws, lit warm by fire bowls, stars above.",
   "6": "a long painted underground tomb corridor, no sky, walls and ceiling covered with vivid scenes of gods and boats in fresh colours with gold, small oil lamps on the floor leading into the depth.",
   "7": "a temple courtyard with two tall white obelisks with golden tips and giant seated stone statues, moonlight from above, fire bowls, a pool with lotus flowers.",
   "U": "a temple ceiling painted deep blue with hundreds of golden stars, held by colossal painted columns converging upwards, warm lamp light from below."}),
 "castle": dict(
  world="Medieval Transylvania, the year 1350, a wild night, mysterious and grand.",
  frame="the black edge of a stone arch, an iron gate, a dark cart",
  light="a full moon breaking through torn bright clouds and warm torch and candle light",
  v={
   "0": "a great stone castle with many pointed towers on a steep crag, black against a huge bright moon and torn silver clouds; one single window high in the tallest tower glows deep orange; mist in the gorge below, a stone bridge leading to it.",
   "1": "an empty medieval great hall: a huge fireplace with a blazing fire, long oak tables with candles, colourful heraldic banners without letters, shields, high wooden vaults.",
   "2": "the castle's gatehouse with a raised iron portcullis and a lowered drawbridge over a misty moat, two big torches burning, their light on the wet stone and mirrored in the water.",
   "3": "inside a round tower: a broad worn stone spiral stair climbs along the wall towards a deep orange glow from above, spider webs, candles in niches.",
   "4": "a windowless crypt under heavy stone vaults, no sky; in the middle of its far wall, tightly shut, a giant iron-bound oak double door with huge fresh claw marks across it; orange light shines brightly through the cracks and under the door; two candles.",
   "5": "an old beech forest road at night, twisted huge trees, bright blue moon mist between them, a small stone wayside shrine with a burning lantern.",
   "6": "a narrow street of a Saxon Transylvanian town with crooked half-timbered houses and small glowing windows, wet cobblestones, a well, lanterns, the moon above the roofs.",
   "7": "a castle armoury: rows of shining suits of plate armour, swords and shields on the walls, lit by torches and a tall window with moonlight.",
   "U": "from the bottom of a castle courtyard straight up: black towers and battlements all round, in the middle the full moon among bright torn clouds."}),
 "interwar": dict(
  world="Bucharest, 'Little Paris', the year 1930, an elegant city at night after rain, empty streets.",
  frame="the black edge of a doorway, a lamp post, an iron railing",
  light="warm glowing street lamps, shop windows and bulbs, mirrored in wet cobblestones, deep blue night sky",
  v={
   "0": "a grand boulevard lined with ornate French-style buildings with many lit windows and iron balconies, in the middle distance a domed neoclassical concert hall with columns, rows of glowing street lamps, everything mirrored in the wet pavement.",
   "1": "the facade of a glamorous art-deco cinema with hundreds of glowing light bulbs along its canopy, blank glowing poster frames without any text, red carpet, mirrored in the wet street.",
   "2": "the big windows of an elegant cafe seen from the street, inside warm golden light, chandeliers, small marble tables, a gramophone on the counter, empty chairs; raindrops on the glass.",
   "3": "a cobbled street with tram rails shining in the wet, a small tram stop with an iron and glass roof and a lit clock without numbers, ornate houses, lamps leading into the distance.",
   "4": "a covered glass-roofed shopping arcade in the Parisian style, curved, yellow glass ceiling, small lit shop windows with hats, toys and radios, a mosaic floor.",
   "5": "a railway station hall with a big black steam locomotive standing at the platform, its lamps shining, clouds of steam lit from behind, iron and glass vault.",
   "6": "a small old courtyard with wooden galleries, ivy, laundry lines, one warm lit window with a vintage radio on the sill, a lantern, a cobbled ground with puddles.",
   "7": "the ornate iron gate of a city park, open, a path with glowing globe lamps along a lake with a small bandstand, trees after rain, mist.",
   "U": "one round glass and iron dome of an elegant arcade filling most of the frame, a big crystal chandelier with glowing bulbs hanging from its middle, raindrops on it, warm yellow light, the blue night above it."}),
 "home": dict(
  world="Today, a big lively European city on a clear evening, contemporary, beautiful, no visible people.",
  frame="the black edge of a wall, a tree trunk, a railing",
  light="deep blue dusk with a last orange glow at the horizon and thousands of warm city lights",
  v={
   "0": "a wide view from a rooftop terrace over a modern city at blue hour: glass towers with lit windows, avenues with streams of light, a river with bridges, the horizon still glowing orange.",
   "1": "a clean modern metro station platform, bright strips of light, shining floor and tiles, empty rails in front, the tunnel mouth at the side dark.",
   "2": "a city park lake at dusk with glowing round lamps, weeping willows, a wooden pier, the lit skyline behind the trees mirrored in the water.",
   "3": "a city street after rain at night, colourful shop lights without text, a zebra crossing, traffic lights, trees with small string lights, reflections on the asphalt.",
   "4": "an empty, cosy bedroom at night, nobody in it: a big cardboard box turned into a time machine with drawn dials, foil and fairy lights stands in the middle on a rug, a glowing globe lamp, toy dinosaurs, books, a telescope at the window with city lights.",
   "5": "a row of tall apartment blocks at blue hour, close together, hundreds of windows lit in warm different colours, balconies with plants, between two of the blocks a wide open gap of bright dusk sky.",
   "6": "a long illuminated suspension bridge over a wide river at dusk, its cables glowing, city lights on the far bank, shimmering reflections.",
   "7": "a playground in the evening with a big slide, swings and a climbing dome, lit by warm lamps, autumn leaves on the ground, blocks with lit windows behind.",
   "U": "a wide rectangle of deep blue evening sky in the middle; from all four edges of the frame the straight glass facades of skyscrapers with hundreds of lit windows rise and converge towards the middle; first stars, a high thin trail of an aeroplane."}),
 "future": dict(
  world="The year 2150, a hopeful, elegant green future where nature and high technology grew together, serene and empty.",
  frame="the dark edge of a smooth white-black organic structure, big tropical leaves",
  light="bright turquoise and golden light from towers and gardens, clear night sky with a huge thin glowing ring of the Earth across it",
  v={
   "0": "a breathtaking city of slender organic towers covered with hanging gardens and waterfalls, soft golden and turquoise lights, sky bridges, above it a gigantic thin luminous orbital ring arching across the starry sky; a calm water basin in front of us.",
   "1": "the base of a space elevator: a colossal slim shaft of light rising from a round island in the sea straight into the stars, glowing rings along it.",
   "2": "a wide curved glass wall of an underwater city: beyond it a bright blue ocean with coral gardens and glowing domes, shafts of light, seen from a dark hall with a polished floor.",
   "3": "a giant glass greenhouse at night, a lush jungle inside with glowing flowers, floating lamps, a small stream, elegant white ribs of the roof.",
   "4": "a hangar deck open to the starry sky, a sleek elegant white spaceship resting on it with soft blue lights, mist on the floor.",
   "5": "a street high in the air between garden towers, transparent walkway, luminous plants, thin streams of light of flying traffic in the distance, no vehicles near.",
   "6": "a huge round window of an orbital station with the bright blue Earth filling half of it, city lights on its night side, sunrise on its rim; dark sleek interior around.",
   "7": "a river of softly glowing water flowing through a park of luminous trees with white and blue leaves, stepping stones, towers with golden windows behind.",
   "U": "a wide starry sky; from the edges of the frame slender white towers with hanging gardens and golden windows rise and converge towards the middle; one immense thin luminous orbital ring crosses the sky as a gentle arc from side to side. One single coherent photograph."}),
 "lab": dict(
  world="A secret laboratory where a time machine is built: a vast old brick and iron hall full of beautiful real scientific machines of brass, copper, glass and dark steel, today, at night, rain outside.",
  frame="dark shelves, cables, the black back of a cabinet",
  light="warm tungsten lamps and bright electric-blue light from the machines",
  v={
   "0": "the time machine itself: a gigantic upright ring of brass, copper coils and glass, three metres high, on a round platform with steps, cables running to it from all sides, inside the ring a soft bright blue shimmering light; control desk with brass dials without numbers.",
   "clock": "the inside of a gigantic tower clock mechanism: huge polished brass gear wheels meshing, a long heavy pendulum, escapement, chains and weights, brightly lit by warm lamps.",
   "power": "a high-voltage generator: two tall Tesla coils with shining toroids and a big copper dynamo with a flywheel, bright violet-blue electric arcs between the coils, ceramic insulators.",
   "atomic": "an atomic clock: a shining steel vacuum chamber with many round glass ports on an optical table, thin bright blue and red laser beams guided by small mirrors, inside the main port a tiny brilliantly glowing blue cloud of atoms.",
   "dating": "a workbench of a palaeontologist: a big slice of an ancient tree trunk with its rings, a large ammonite fossil, a dinosaur skull, rock layers in a glass case, a microscope, a magnifier lamp shining brightly on them.",
   "gyro": "a giant gyroscope: a heavy polished brass wheel spinning inside three nested steel rings on a stand, taller than a man, bright rim light, a globe and brass navigation instruments beside it.",
   "6": "a tall wall of dark wooden shelves and glass cabinets full of clocks, hourglasses, old instruments, jars and rolled maps, small lamps, a rolling ladder.",
   "7": "a huge arched industrial window with rain running down the glass, blue night light and distant city lights behind it, in front of it a desk with a lit green lamp, sketches of gears without writing, a coat on a chair.",
   "U": "a great iron and glass dome above the laboratory, rain on it, chains, pulleys and hanging tungsten lamps converging upwards, a big brass ring hanging in the middle."}),
}


# What stands black and near in each view: never the same twice, so nine pictures in a room are nine places, not one with nine backdrops.
FRAMES = {
 "dinosaurs": {"1": "leaning palm trunks and long hanging moss", "2": "low broad fern fronds at the bottom corners", "3": "wet black boulders and one thick hanging liana",
               "4": "a rotten stump on one side, tall horsetail stems on the other", "5": "grass and ferns along the lowest edge, one thin leaning palm at the far left", "6": "cattail reeds and a crooked dead branch from above",
               "7": "big round leaves like gunnera and a vine curtain"},
 "ice": {"1": "jagged dark rock and long icicles hanging from above", "2": "snow-covered boulders, open sky above", "3": "dark blue ice folds", "4": "two snowy spruce trees", "5": "snowy spruce branches hanging in from above",
         "6": "black wet rock on both sides", "7": "a dark cairn of stones on one side, a dead twisted pine on the other"},
 "stone": {"1": "a wooden scaffold of poles and a boulder", "2": "dark rock ribs", "3": "stalagmites", "4": "a pile of antlers and dark rock", "5": "tall grass and a carved stone's edge",
           "6": "reeds and a wooden boat's prow", "7": "hanging furs and a rack of spears"},
 "egypt": {"1": "two dark column bases", "2": "papyrus stalks and a palm frond", "3": "a big jar and a statue's back", "4": "the corners of a dark stone doorway", "5": "a dark stone wall edge and one palm trunk",
           "6": "door posts of dark stone", "7": "lotus plants in a dark basin and a sphinx statuette's back"},
 "castle": {"1": "backs of high carved chairs", "2": "dark willow branches and reeds", "3": "a stone pillar and an iron candle stand", "4": "crypt pillars", "5": "gnarled tree trunks and roots",
            "6": "a barrel and a wooden post", "7": "a rack of lances and a hanging chain"},
 "interwar": {"1": "a vintage motor car's edge and a tree trunk", "2": "a cafe chair and a potted plant", "3": "a tree and a bench", "4": "a dark marble pillar and a brass rail",
              "5": "luggage trolleys with suitcases and an iron pillar", "6": "a wooden stair rail and vine leaves", "7": "bare chestnut trees and a park bench"},
 "home": {"1": "a concrete pillar and a bench", "2": "willow branches and tall grass", "3": "a parked bicycle and a tree trunk", "4": "a curtain and a toy box", "5": "a balcony's flower pots",
          "6": "reeds and a mooring post", "7": "a bench and a tree trunk with a few leaves"},
 "future": {"1": "smooth rocks and tall sea grass", "2": "curved dark ribs of the hall", "3": "big monstera leaves", "4": "cargo pods and a cable arm", "5": "hanging vines and a curved rail",
            "6": "two sleek dark seats", "7": "reeds and round stones"},
 "lab": {"clock": "a dark gear's edge and a chain", "power": "a rack of big dark insulators and a cable", "atomic": "the edge of an optical bench and a microscope", "dating": "stacks of books and a fossil",
         "gyro": "a tool rack and a coat stand", "6": "a ladder and a big dark globe", "7": "a plant and a high-backed chair"},
}
