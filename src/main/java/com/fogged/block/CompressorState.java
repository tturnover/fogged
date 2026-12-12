package com.fogged.block;

/** What the unit's air is doing. */
public enum CompressorState {
    /** No power. */
    OFF,
    NO_INTAKE,
    /** Its outlet is walled off. */
    BLOCKED,
    /** Its room is bigger than any that holds air ({@link com.fogged.AirConfig#POCKET_MAX_VOLUME}). */
    OVERSIZE,
    /** Air is going out of its room through a hole below the air line. */
    LEAK,
    /** Pumping its room up. */
    PRESSURIZING,
    /** Its room is full. */
    SEALED,
    /** Every intake feeding it is in the murk without a filter. */
    UNFILTERED,
    /** Every intake that could feed it has a clogged filter: change them. */
    CLOGGED,
    /** A redstone signal has it stopped. */
    STOPPED,
    /** Its room is open to the air over the murk: there is nothing to hold. */
    VENTED;

    static CompressorState of(int ordinal) {
        return ordinal >= 0 && ordinal < values().length ? values()[ordinal] : OFF;
    }
}
