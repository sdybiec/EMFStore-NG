package com.humanfactor.emf.repository.clientkit.realtime;

/**
 * The transient editor activity an {@link UpdateAdmission} weighs beyond the committed/pending state (offline-client spec §10.4):
 * whether a composite edit is open right now, and how long since the user's last local edit. The workbench backs
 * this with the active editor's change recorder and a last-keystroke timestamp; headless callers use {@link #NONE},
 * which reports no open composite and an unbounded idle time (so an idle policy always admits).
 */
public interface EditActivity {

    /** True while a composite/transaction edit is open (a multi-step change the user has not finished). */
    boolean compositeOpen();

    /** Milliseconds since the user's last local edit; {@link Long#MAX_VALUE} when there is no recent edit. */
    long millisSinceLastEdit();

    /** The quiescent default: no open composite, unbounded idle — an idle-only policy always admits. */
    EditActivity NONE = new EditActivity() {
        @Override
        public boolean compositeOpen() {
            return false;
        }

        @Override
        public long millisSinceLastEdit() {
            return Long.MAX_VALUE;
        }
    };
}
