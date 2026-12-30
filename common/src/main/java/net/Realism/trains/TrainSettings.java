package net.Realism.trains;

import net.minecraft.nbt.CompoundTag;


public class TrainSettings {
    public enum tiltSetting{
        DISABLED, NONE,PASSIVE,ACTIVE,CUSTOM;
    }
    public enum accelerationSetting{
        NONE,REALISTIC, CUSTOM;
    }
    public TrainSettings trainSettings(tiltSetting ts, accelerationSetting as){
        this.ts = ts;
        this.as = as;
        return this;
    }

    public tiltSetting ts = tiltSetting.NONE;
    public accelerationSetting as = accelerationSetting.REALISTIC;
    /** Active train control / STM mode; OFF means native ETCS. */
    public StmMode stmMode = StmMode.OFF;
    /** CBTC ATO (automatic train operation) engaged. */
    public boolean atoEnabled = false;
    /** CBTC block system: true = moving block (移动闭塞), false = quasi-moving block (准移动闭塞). */
    public boolean cbtcMovingBlock = true;
    /** CBTC moving-block safety margin in metres; 0 = automatic (2 carriage lengths). */
    public double cbtcMarginM = 0.0;
    /** Show the ahead track schematic strip under the CBTC DMI (off by default). */
    public boolean cbtcShowSchematic = false;
    /**
     * AFB (automatic braking intervention), a global train function that stays engaged across
     * control-system switches: the curve modes (ETCS, PZB/LZB, CBTC) brake down to the
     * speed-distance curve and TVM430 applies maximum braking once its limit is exceeded.
     * Below the 45 km/h release speed AFB does not brake. Off by default.
     */
    public boolean afbEnabled = false;
    /**
     * ETCS Hybrid Level 3: a block occupied only by another train is split into virtual
     * sub-sections of the server-configured VSS length. Session state only: it is carried in
     * sync packets but every train load starts in L2, so the driver has to switch to L3
     * manually. Requires AFB brake intervention and native ETCS (no STM); clearing either
     * leaves L3 automatically.
     */
    public boolean etcsLevel3 = false;

    public double customAcceleration = 1.0;

    public float customMaxTilt = 5.0f;

    public Double customMinSpeed = 40.0;

    public float customTiltIntensity = 1.0f;

    public boolean Inside = true;

    public boolean isInside() {
        return Inside;
    }

    /** Independent copy, used by the DMI settings page so an edit can be cancelled. */
    public TrainSettings copy() {
        TrainSettings copy = new TrainSettings();
        copy.ts = ts;
        copy.as = as;
        copy.stmMode = stmMode;
        copy.atoEnabled = atoEnabled;
        copy.cbtcMovingBlock = cbtcMovingBlock;
        copy.cbtcMarginM = cbtcMarginM;
        copy.cbtcShowSchematic = cbtcShowSchematic;
        copy.afbEnabled = afbEnabled;
        copy.etcsLevel3 = etcsLevel3;
        copy.customAcceleration = customAcceleration;
        copy.customMaxTilt = customMaxTilt;
        copy.customMinSpeed = customMinSpeed;
        copy.customTiltIntensity = customTiltIntensity;
        copy.Inside = Inside;
        return copy;
    }

    public boolean isTiltDisabled() {
        return  ts== tiltSetting.DISABLED;};

    public boolean isTiltActive() {
        return ts == tiltSetting.ACTIVE;
    }

    public boolean isTiltPassive() {
        return ts == tiltSetting.PASSIVE;
    }

    public boolean isTiltCustom() {
        return ts == tiltSetting.CUSTOM;
    }

    public boolean isTiltNone() {
        return ts == tiltSetting.NONE;
    }

    public boolean isAccelerationRealistic() {
        return as == accelerationSetting.REALISTIC;
    }

    public boolean isAccelerationCustom() {
        return as == accelerationSetting.CUSTOM;
    }

    public boolean isAccelerationNone() {
        return as == accelerationSetting.NONE;
    }

    public static tiltSetting tiltFromString(String s) {
        if (s == null) return tiltSetting.NONE;
        try {
            return tiltSetting.valueOf(s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return tiltSetting.NONE;
        }
    }

    public CompoundTag savetoNBT(){
        CompoundTag tag = new CompoundTag();
        tag.putString("TiltSetting", this.ts.toString());
        tag.putString("AccelerationSetting", this.as.toString());
        tag.putString("StmMode", this.stmMode.name());
        tag.putBoolean("AtoEnabled", this.atoEnabled);
        tag.putBoolean("CbtcMovingBlock", this.cbtcMovingBlock);
        tag.putDouble("CbtcMarginM", this.cbtcMarginM);
        tag.putBoolean("CbtcShowSchematic", this.cbtcShowSchematic);
        tag.putBoolean("AfbEnabled", this.afbEnabled);
        tag.putBoolean("EtcsLevel3", this.etcsLevel3);
        tag.putDouble("CustomAcceleration", this.customAcceleration);
        tag.putFloat("CustomMaxTilt", this.customMaxTilt);
        tag.putDouble("CustomMinSpeed", this.customMinSpeed);
        tag.putFloat("CustomTiltIntensity", this.customTiltIntensity);
        tag.putBoolean("Inside", this.Inside);
        return tag;
    }

    public static TrainSettings fromNBT(CompoundTag tag){
        TrainSettings settings = new TrainSettings();
        settings.ts = tiltFromString(tag.getString("TiltSetting"));
        settings.as = accelerationSetting.valueOf(tag.getString("AccelerationSetting"));
        settings.stmMode = StmMode.fromString(tag.getString("StmMode"));
        settings.atoEnabled = tag.getBoolean("AtoEnabled");
        settings.cbtcMovingBlock = !tag.contains("CbtcMovingBlock") || tag.getBoolean("CbtcMovingBlock");
        settings.cbtcMarginM = tag.getDouble("CbtcMarginM");
        settings.cbtcShowSchematic = tag.contains("CbtcShowSchematic") && tag.getBoolean("CbtcShowSchematic");
        settings.afbEnabled = tag.contains("AfbEnabled") && tag.getBoolean("AfbEnabled");
        settings.etcsLevel3 = tag.contains("EtcsLevel3") && tag.getBoolean("EtcsLevel3");
        settings.customAcceleration = tag.getDouble("CustomAcceleration");
        settings.customMaxTilt = tag.getFloat("CustomMaxTilt");
        settings.customMinSpeed = tag.getDouble("CustomMinSpeed");
        settings.customTiltIntensity = tag.getFloat("CustomTiltIntensity");
        settings.Inside = tag.getBoolean("Inside");
        return settings;
    }
}