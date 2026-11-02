package io.github.bogdanr.polyorama.core.instrument

/** Editable demos: original grooves/voicings; the only supplied lead melody is public domain. */
object PreviewJams {
    fun catalogue()=listOf(
        mapOf("id" to "lucky_chords","title" to "demo_lucky_title","description" to "demo_lucky_help","bpm" to 116,"bars" to 4),
        mapOf("id" to "french_house","title" to "demo_house_title","description" to "demo_house_help","bpm" to 122,"bars" to 4),
        mapOf("id" to "joy_house","title" to "demo_joy_title","description" to "demo_joy_help","bpm" to 122,"bars" to 8))
    fun create(id:String):Session {
        require(id in listOf("lucky_chords","french_house","joy_house")) { "unknown demo" }
        val lucky=id=="lucky_chords";val joy=id=="joy_house";val bars=if(joy)8 else 4
        val roots=if(lucky)listOf(35,38,30,40) else if(joy)listOf(36,43,36,43,36,41,36,43) else listOf(33,41,38,40)
        // Common Bm–D–F#m–E harmony for a chord study; no song riff or vocal melody is reproduced.
        val voicings=if(lucky)listOf(listOf(59,62,66,69),listOf(57,62,66,69),listOf(57,61,64,68),listOf(56,59,64,68))
            else if(joy)listOf(listOf(60,64,67),listOf(59,62,67),listOf(60,64,67),listOf(59,62,67),listOf(60,64,67),listOf(60,65,69),listOf(60,64,67),listOf(59,62,67))
            else listOf(listOf(57,60,64,67),listOf(57,60,64,65),listOf(57,60,62,65),listOf(55,59,62,64))
        val drums=ArrayList<Note>();val bass=ArrayList<Note>();val chords=ArrayList<Note>();val lead=ArrayList<Note>()
        for(bar in 0 until bars) {
            val at=bar*BAR
            for(beat in 0..3) {
                drums+=Note(at+beat*96,12,36,if(beat==0).78 else .66)
                if(beat%2==1) { drums+=Note(at+beat*96,14,38,.48);drums+=Note(at+beat*96+3,12,39,.3) }
                drums+=Note(at+beat*96,8,42,.24)
                drums+=Note(at+beat*96+48,16,if(beat==3)46 else 42,if(beat==3).34 else .43)
            }
            if(bar%4==3)drums+=Note(at+360,10,38,.24)
            for((i,tick) in listOf(0,72,144,216,288,336).withIndex())
                bass+=Note(at+tick,if(i==5)36 else if(i%2==0)48 else 24,roots[bar]+if(i==3)12 else if(i==5)7 else 0,if(i%2==0).65 else .48)
            for((hit,tick) in listOf(24,120,168,264,312).withIndex())for((i,pitch) in voicings[bar].withIndex())
                chords+=Note(at+tick+i,if(hit==2)30 else 42,pitch,if(hit%2==0).46 else .36)
        }
        if(joy) {
            // Beethoven, Symphony No. 9 (1824), opening eight bars of the public-domain theme.
            val melody=listOf(listOf(76,76,77,79),listOf(79,77,76,74),listOf(72,72,74,76),listOf(76,74,74),
                listOf(76,76,77,79),listOf(79,77,76,74),listOf(72,72,74,76),listOf(74,72,72))
            melody.forEachIndexed { bar,notes ->
                val ticks=if(notes.size==4)listOf(0,96,192,288) else listOf(0,144,192)
                notes.forEachIndexed { i,pitch -> lead+=Note(bar*BAR+ticks[i],if(notes.size==3 && i==2)174 else if(notes.size==3 && i==0)132 else if(notes.size==3)36 else 84,pitch,.58) }
            }
        } else if(!lucky) {
            val phrase=listOf(76,79,81,79,72,76,74,71)
            phrase.forEachIndexed { i,pitch -> lead+=Note((i/2)*BAR+if(i%2==0)144 else 288,if(i%2==0)48 else 72,pitch,.42) }
        }
        val parts=listOf(
            Part(258,parameters=mapOf(Parameter.LEVEL to .62,Parameter.REVERB to .04)),
            Part(0,parameters=mapOf(Parameter.LEVEL to .58,Parameter.CUTOFF to .39,Parameter.RESONANCE to .08,Parameter.ATTACK to 0.0,Parameter.DECAY to .52,Parameter.SUSTAIN to .48,Parameter.RELEASE to .25,Parameter.REVERB to .02),voice=VoiceSettings(VoiceMode.MONO,55)),
            Part(7,parameters=mapOf(Parameter.LEVEL to .48,Parameter.CUTOFF to .72,Parameter.RESONANCE to .12,Parameter.ATTACK to .015,Parameter.DECAY to .47,Parameter.SUSTAIN to .16,Parameter.RELEASE to .34,Parameter.CHORUS to .18,Parameter.REVERB to .12)),
            Part(7,parameters=mapOf(Parameter.LEVEL to .5,Parameter.CUTOFF to .8,Parameter.ATTACK to .015,Parameter.DECAY to .56,Parameter.SUSTAIN to .55,Parameter.RELEASE to .42,Parameter.DELAY to .12,Parameter.FEEDBACK to .25,Parameter.REVERB to .13)))
        val pattern=Pattern(bars,listOf(Clip(drums),Clip(bass),Clip(chords),Clip(lead)))
        return Session(name=if(lucky)"Get Lucky · chord study" else if(joy)"Ode to Joy · house jam" else "Night circuit",bpm=if(lucky)116 else 122,parts=parts,
            patterns=List(8) { if(it==0)pattern else Pattern(bars) })
    }
}
