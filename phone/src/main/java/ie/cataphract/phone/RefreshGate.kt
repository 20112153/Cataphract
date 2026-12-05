package ie.cataphract.phone

/** Serialize refreshes. A forced request arriving mid-read schedules a further read;
 * callers receive completion only after all coalesced requests have been serviced. */
internal class RefreshGate {
    private var running=false
    private var repeat=false
    private val callbacks=mutableListOf<()->Unit>()
    @Synchronized fun submit(force:Boolean,done:()->Unit):Boolean{
        callbacks.add(done)
        if(running){if(force)repeat=true;return false}
        running=true
        return true
    }
    @Synchronized fun complete():List<()->Unit>?{
        if(repeat){repeat=false;return null}
        running=false
        return callbacks.toList().also{callbacks.clear()}
    }
    @Synchronized fun active()=running
}
