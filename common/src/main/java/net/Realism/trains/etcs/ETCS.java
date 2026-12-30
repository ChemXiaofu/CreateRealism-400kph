package net.Realism.trains.etcs;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import com.simibubi.create.content.trains.entity.Train;
import com.simibubi.create.content.trains.graph.EdgePointType;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.station.GlobalStation;
import net.Realism.Interfaces.ITrainInterface;
import net.Realism.RNetworking;
import net.Realism.RealismExpectPlatform;
import net.Realism.compat.TramwaysCompat;
import net.Realism.config.RealismConfig;
import net.Realism.network.*;
import net.Realism.trains.*;
import net.Realism.trains.SignalFinder.SignalScanResult;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;

import java.util.*;
import java.util.stream.Stream;

import static net.Realism.network.SteerDirectionPacket.KeyPressType.*;
import static net.Realism.trains.etcs.ETCSsounds.*;
import static net.Realism.trains.etcs.ETCStools.optimizedRenderSpeedCurve;
import static net.Realism.trains.etcs.ETCStools.renderElement;


public class ETCS {
    boolean backward = false;
    public Train train;
    public SignalScanResult previousSignalScanResult;
    boolean previousBackward;

    private double speedLimit = -1; // -1 means no limit
    private double distanceToSignal = 0;
    /** Name of the next station along the guided route, synced from the server (CBTC 9区). */
    private String cachedNextStation = "";
    // Unused since the needle became a render-time calculation; still carried in the
    // sync packet and NBT so mixed 0.6.x clients stay wire-compatible.
    private float needleRotationDegrees = 0;

    // Last update timestamp to handle client/server synchronization
    private long lastUpdateTime = 0;

    // CBTC needle: server-synced actual speed (km/h) extrapolated between packets and smoothed
    // per frame, so the needle follows ATO acceleration smoothly instead of stepping on the
    // slower client-side train speed updates.
    private double syncedSpeedKmh = -1;
    private double previousSyncedSpeedKmh = -1;
    private long syncedSpeedTimeMs = 0;
    private long previousSyncedSpeedTimeMs = 0;
    private double renderedSpeedKmh = 0;
    private long lastSpeedRenderMs = 0;
    private static final double SPEED_SMOOTH_TIME_S = 0.06;

    private boolean needsSync = false;
    private long lastSyncTime = 0;
    private static final int SYNC_INTERVAL_MS = 200; // Sync every 200ms

    private int curvedropping;
    private int diffrenceCounter = 0;
    /** Last tick's ETCS Hybrid L3 state, used to reset the scan debounce on level changes. */
    private boolean hybridL3WasActive = false;
    private int zoom = 1;
    // Flag to trigger info sound when a new route is detected
    private boolean pendingBeepSound = false;

    // Braking distances
    private double cachedEmergencyBrakingDist;
    private double cachedServiceBrakingDist;
    private double cachedWarningBrakingDist;
    private boolean cachedCurveIsDropping = false;
    private double cachedAllowedSpeed = -1;
    private List<SpeedLimit> cachedSpeedLimits = new ArrayList<>();
    private double distanceToBrakingPoint = 0;

    // Route guidance display state (server-computed, synced to clients).
    private double cachedDistToDestination = -1;
    private boolean cachedDestBehind = false;
    private RouteTurnFinder.TurnDir cachedTurnDir = RouteTurnFinder.TurnDir.NONE;
    private double cachedTurnDistance = -1;
    private RouteTurnFinder.TurnDir cachedTurn2Dir = RouteTurnFinder.TurnDir.NONE;
    private double cachedTurn2Distance = -1;

    // DMI settings pages: drawn in place of the route overview / target panel while open
    // (focused cab screen only, client side).
    private boolean routeSettingsOpen = false;
    /** 0 = route guidance menu, 1 = station list, 2 = train settings, 3 = STM system switch. */
    private int routeSettingsPage = 0;
    private int routeSettingsIndex = 0;
    private int routeSettingsScroll = 0;
    private List<String> routeSettingsStations = List.of();
    private List<String> routeSettingsFiltered = List.of();
    private String routeSettingsQuery = "";
    // CBTC's own settings menu (opened by the CBTC MENU key). Kept separate from the ETCS
    // route/train/STM pages: it configures CBTC-only options (block system, safety margin).
    private boolean cbtcMenuOpen = false;
    private int cbtcMenuIndex = 0;
    private boolean cbtcMarginEditing = false;
    /** Ahead track schematic last received from the server (CBTC strip under the DMI). */
    private RouteSchematic cachedSchematic = RouteSchematic.empty();
    private boolean cbtcMarginEditFromAuto = false;
    private boolean cbtcMarginTouched = false;
    private double cbtcMarginDraft = 0;
    private static final int CBTC_MENU_ROWS = 4;
    private static final int ROUTE_MENU_ITEMS = 3;
    private static final int ROUTE_SETTINGS_ROWS = 14;
    // Settings page geometry, in DMI texture units. Rendering and mouse hit-testing share
    // these so a click always lands on the row the driver sees.
    private static final int SETTINGS_X = 279;
    private static final int SETTINGS_Y = 14;
    private static final int SETTINGS_W = 212;
    private static final int SETTINGS_H = 339;
    /** Flat background colour of the DMI bezel artwork, used to blank ETCS-only regions. */
    private static final int DMI_BG = 0xFF07080A;

    /** Search bar bounds in DMI units, shared with the client's native IME input anchor. */
    public static int searchBarDmiX() { return SETTINGS_X + 8; }
    public static int searchBarDmiY() { return SETTINGS_Y + 28; }
    public static int searchBarDmiWidth() { return SETTINGS_W - 16; }
    public static int searchBarDmiHeight() { return 20; }
    private static final int ROUTE_MENU_TOP = SETTINGS_Y + 32;
    private static final int ROUTE_MENU_ROW_H = 22;
    private static final int STATION_LIST_TOP = SETTINGS_Y + 56;
    private static final int STATION_ROW_H = 18;
    private static final int TRAIN_SETTINGS_TOP = SETTINGS_Y + 34;
    private static final int TRAIN_SETTINGS_ROW_H = 22;
    private static final int STM_PAGE = 3;
    private static final int STM_MENU_TOP = SETTINGS_Y + 32;
    private static final int STM_MENU_ROW_H = 24;

    // Train settings page (page 2), edited as a draft and committed by ENTER.
    private TrainSettings trainSettingsDraft;
    private boolean trainSettingsEditing = false;
    private static final int TS_TILT_MODE = 0;
    private static final int TS_TILT_DIRECTION = 1;
    private static final int TS_MIN_SPEED = 2;
    private static final int TS_MAX_TILT = 3;
    private static final int TS_TILT_INTENSITY = 4;
    private static final int TS_ACCEL_MODE = 5;
    private static final int TS_ACCEL_VALUE = 6;
    private static final int TS_AFB = 7;

    /**
     * AFB release speed (km/h). Below this speed AFB never brakes, so the driver can stop at
     * a station or shunt past a red signal without the automatic brake interfering.
     */
    public static final double AFB_RELEASE_SPEED_KMH = 45.0;
    /** Speed margin (km/h) above the braking target before AFB intervenes. */
    private static final double AFB_TRIGGER_EPS_KMH = 0.01;
    // AFB braking target (km/h) computed by applyAfb each server tick; NaN while AFB is not active.
    private double afbCapKmh = Double.NaN;
    /** True when the active mode uses trigger-type maximum braking (TVM430 and Hybrid L3). */
    private boolean afbMaxBrake = false;
    /** Set by clampAfbManualTarget when Create's control handler already applied this tick. */
    private boolean afbControlledThisTick = false;

    private boolean plusKeyWasDown = false;
    private boolean minusKeyWasDown = false;
    private long lastKeyPressTime = 0;
    private static final long KEY_COOLDOWN_MS = 300;

    // ETCS level switch (L2 <-> Hybrid L3): the level marker proposes the change, the confirm
    // key has to be pressed within this window, otherwise nothing happens.
    private static final long LEVEL3_CONFIRM_WINDOW_MS = 10_000L;
    private boolean level3ConfirmPending = false;
    private boolean level3ConfirmTarget = false;
    private long level3ConfirmDeadlineMs = 0L;

    private int trackspeedlimit = 400;
    public ETCS(Train train) {
        this.train = train;
    }

    public boolean toUpdate = false;

    /**
     * Update method to be called during game logic/tick updates.
     * This handles all calculations independent of rendering.
     */
    public void update() {
        // Record update time
        this.lastUpdateTime = System.currentTimeMillis();

        // Determine train direction
        if (train.speed < 0) {
            previousBackward = backward;
            backward = true;
        } else if (train.speed > 0) {
            previousBackward = backward;
            backward = false;
        }
        ReciveKeys();



        // When the driver has set a destination station, scan along that route and stop there.
        RouteGuidance guidance = RouteGuidanceManager.getForTrain(train);
        if (guidance != null) {
            RouteGuidanceManager.ensurePath(train, guidance);
            if (!guidance.valid) guidance = null;
        }
        if (guidance != null) {
            cachedDistToDestination = Math.abs(guidance.distanceToDestination);
            cachedDestBehind = guidance.destinationBehindTrain;
            cachedNextStation = guidance.nextStationName == null ? "" : guidance.nextStationName;
            java.util.List<RouteTurnFinder.TurnInfo> turns = RouteTurnFinder.findNextTurns(train, guidance, backward);
            if (!turns.isEmpty()) {
                cachedTurnDir = turns.get(0).dir();
                cachedTurnDistance = turns.get(0).distance();
            } else {
                cachedTurnDir = RouteTurnFinder.TurnDir.NONE;
                cachedTurnDistance = -1;
            }
            if (turns.size() > 1) {
                cachedTurn2Dir = turns.get(1).dir();
                cachedTurn2Distance = turns.get(1).distance();
            } else {
                cachedTurn2Dir = RouteTurnFinder.TurnDir.NONE;
                cachedTurn2Distance = -1;
            }
        } else {
            cachedDistToDestination = -1;
            cachedDestBehind = false;
            cachedNextStation = "";
            cachedTurnDir = RouteTurnFinder.TurnDir.NONE;
            cachedTurnDistance = -1;
            cachedTurn2Dir = RouteTurnFinder.TurnDir.NONE;
            cachedTurn2Distance = -1;
        }
        // LZB supervises target distances up to 12.8 km; the ETCS planning zoom must not
        // shrink the LZB scan range (otherwise the target only appears once the train is
        // already within 4000/zoom metres, e.g. 2 km at zoom 2).
        StmMode activeMode = activeStmMode();
        boolean cbtcMode = activeMode == StmMode.CBTC;
        // CBTC moving block: stop targets follow other trains instead of fixed block boundaries.
        boolean cbtcMovingBlock = cbtcMode && isCbtcMovingBlockEnabled();
        // ETCS Hybrid L3: a block occupied only by another train is refined into virtual
        // sub-sections of the configured VSS length (see HybridL3 / SignalFinder).
        boolean hybridL3 = isEtcsLevel3Active(activeMode);
        double hybridVss = hybridL3 ? RealismConfig.etcsVssLengthM() : 0.0;
        // Engaging / leaving L3 changes the scan semantics; drop the debounce history so the
        // first L3 (or L2) scan is not held back as a spurious target jump.
        if (hybridL3 != hybridL3WasActive) {
            hybridL3WasActive = hybridL3;
            previousSignalScanResult = null;
            diffrenceCounter = 0;
        }
        double scanRange = 4000.0 / zoom;
        if (activeMode.isPzbLzb()) {
            scanRange = Math.max(scanRange, Lzb.MAX_DISTANCE_M);
        }
        if (hybridL3) {
            scanRange = Math.max(scanRange, level3ScanRangeM());
        }
        // Keep red signals within 5 m as stop targets wherever the signal itself is the stop
        // target (CBTC quasi-moving block and ETCS Hybrid L3).
        boolean strictSignals = cbtcMode || hybridL3;
        SignalScanResult s = guidance != null
                ? SignalFinder.scanAheadForSignals(train, scanRange, backward, guidance, cbtcMovingBlock, strictSignals, hybridVss)
                : SignalFinder.scanAheadForSignals(train, scanRange, backward, null, cbtcMovingBlock, strictSignals, hybridVss);

        // Logic to decide whether to use previous scan result
        if (previousSignalScanResult != null) {
            if (diffrenceCounter<10){
            // Hybrid L3 advances the stop target one virtual sub-section at a time when the
            // preceding train clears a section, so one VSS step must not be filtered out.
            double jumpThreshold = hybridL3 ? hybridVss + 1.0 : 30.0;
            if (((Math.abs(s.getDistanceToClosestOccupiedSignal() - previousSignalScanResult.getDistanceToClosestOccupiedSignal()) > jumpThreshold)
                    && backward == previousBackward)) {

                diffrenceCounter += 1;
                s = previousSignalScanResult;
            }}
            else {
                pendingBeepSound = true;
                diffrenceCounter = 0;
            }
        }
        this.previousSignalScanResult = s;
        this.distanceToSignal = s.getDistanceToClosestOccupiedSignal();

        // Process tram signs for speed limits
        if (RealismExpectPlatform.isModLoaded("tramways")) {
            if (trackspeedlimit==0){
                trackspeedlimit = 20;
            }
            cachedSpeedLimits = TramwaysCompat.processTramSigns(s,train.maxSpeed()*20*3.6f,train);
        } else {
            // Reset speed limits when Tramways isn't loaded
            cachedSpeedLimits = new ArrayList<>();
            trackspeedlimit = 400;
        }

        float distance = (float) s.getDistanceToClosestOccupiedSignal();
        float maxDeceleration = train.acceleration() * 2f * 400;
        // Each system supervises its own ceiling: ETCS 400, TVM430 320, LZB 300, CBTC 160.
        // The braking curve itself is the same ETCS calculation for all of them.
        int effectiveTrackLimit = switch (activeMode) {
            case CBTC -> Math.min(trackspeedlimit, Cbtc.MAX_SPEED_KMH);
            case STM_PZB_LZB -> Math.min(trackspeedlimit, Lzb.MAX_SPEED_KMH);
            case STM_FRANCE -> Math.min(trackspeedlimit, Tvm430.MAX_SPEED);
            default -> Math.min(trackspeedlimit, 400);
        };
        updateBrakingDistances(effectiveTrackLimit,0);
        speedLimit = Math.min(calculateAllowedSpeed(distance, maxDeceleration, effectiveTrackLimit),
                effectiveTrackLimit);
        updateBrakingDistances((int) (train.speed*20*3.6f),0);
        if (cachedAllowedSpeed > speedLimit){
            cachedCurveIsDropping = true;
            curvedropping =0;
        }
        else {
            curvedropping+=1;
            if (curvedropping >10){
            cachedCurveIsDropping = false;}
        }
        cachedAllowedSpeed = speedLimit;
        applyCbtcAto(activeMode, guidance);
        applyAfb(activeMode);

        // Needle rotation is computed client-side at render time, from the viewer's
        // own km/h-vs-mph setting - computing it here would read the client config
        // on the dedicated server, where that spec is never loaded.

        // Update braking distances


        // After calculations are done
        markDirty();

        // Call sync at the end of update
        // Save state to train's NBT

        // Send data to clients if needed
        syncToClients();
    }

    public void start(){
        toUpdate = true;
        // A different train means a different drive: start a fresh message archive.
        ETCSMessages.beginDrive(train.id);
        // A sync received before the drive began can already have flagged the destination
        // behind; re-post the sticky advisory so it is visible for this drive.
        if (cachedDestBehind) {
            ETCSMessages.push("behind", ETCSMessages.Severity.ADVISORY,
                    Component.translatable("realism.etcs.msg.dest_behind").getString(), 0);
        }
        RNetworking.sendToServer(new ETCSStartStopPacket(toUpdate,train.id));
    }

    public void stop(){
        toUpdate = false;
        afbCapKmh = Double.NaN;
        afbMaxBrake = false;
        afbControlledThisTick = false;
        cancelLevel3Pending();
        RNetworking.sendToServer(new ETCSStartStopPacket(toUpdate,train.id));
    }
    /**
     * Render method to be called during render cycle (HUD mode).
     * Only contains rendering code, using data calculated in update().
     * <p>
     * While the focused ETCS cab screen ({@link net.Realism.gui.ETCSGui#isOpen()}) is open,
     * the HUD copy is paused so there is exactly one visible driver-machine interface -
     * the focused one draws the very same shared render below.
     */
    public void render(GuiGraphics graphics) {
        if (net.Realism.gui.ETCSGui.isOpen()) {
            return;
        }
        double ScaleFactor = RealismConfig.CLIENT.ETCSSize.get();
        int screenWidth = Minecraft.getInstance().getWindow().getGuiScaledWidth();
        int xPos = (int) ((screenWidth/ScaleFactor) - 536);  // 10 scaled pixels from right edge
        int yPos = 0;
        sendKeysToServer();
        renderDMI(graphics, xPos, yPos, ScaleFactor);
    }

    /**
     * Focused mode: the identical DMI, drawn at the given origin and scale (e.g. centered
     * inside the interactive cab window). No input polling - the window routes keyboard
     * and mouse input through the same {@link #sendKeysToServer()}/{@link net.Realism.gui.ETCSGui} actions.
     */
    public void renderFocused(GuiGraphics graphics, int xPos, int yPos, double scaleFactor) {
        renderDMI(graphics, xPos, yPos, scaleFactor);
    }

    /**
     * The one and only DMI drawing routine used by both the HUD overlay and the focused
     * cab screen, so both always show the same thing. Origin is given in texture units
     * (536x401); the pose is scaled by {@code scaleFactor} inside.
     */
    private void renderDMI(GuiGraphics graphics, int xPos, int yPos, double ScaleFactor) {
        // Expire a level switch proposal whose 10 second window has passed.
        if (level3ConfirmPending) isLevel3ConfirmPending();
        // Load the most current data before rendering
        PoseStack posestack = graphics.pose();
        posestack.pushPose();
        posestack.scale((float) ScaleFactor, (float) ScaleFactor, (float) ScaleFactor);

        if (zoom == 0){
            zoom = 1;
        }
        StmMode stmMode = activeStmMode();
        if (stmMode != StmMode.STM_FRANCE) lastTvmSpeed = -1;

        // CBTC is a completely separate display: its own full-screen background replaces the
        // whole ETCS bezel (and every ETCS supervision element), so nothing ETCS is drawn here.
        if (stmMode == StmMode.CBTC) {
            ResourceLocation cbtcTexture = new ResourceLocation("realism:textures/cbtc.png");
            RenderSystem.setShaderTexture(0, cbtcTexture);
            graphics.blit(cbtcTexture,
                    xPos, yPos,
                    0, 0,
                    536, 401,
                    536, 401);
            if (pendingBeepSound) {
                Minecraft mc = Minecraft.getInstance();
                if (mc.level != null) {
                    playBeepSound();
                }
                pendingBeepSound = false;
            }
            renderCbtcMode(graphics, xPos, yPos);
            if (routeSettingsOpen) {
                renderRouteSettings(graphics, xPos, yPos);
            }
            if (cbtcMenuOpen) {
                renderCbtcMenu(graphics, xPos, yPos);
            }
            updateWarningLoop();
            posestack.popPose();
            return;
        }

        // Render the ETCS panel background
        String zoomTexture = String.format("realism:textures/etcszoom%d.png", zoom);
        RenderSystem.setShaderTexture(0, new ResourceLocation(zoomTexture));
        graphics.blit(new ResourceLocation(zoomTexture),
                xPos, yPos,   // screen position
                0, 0,         // texture position (top left of texture)
                536, 401,   // width and height to render
                536, 401);  // texture width and height

        if (!stmMode.isEtcs()) {
            // STM systems do not use the ETCS speed arc or planning area: blank the
            // ETCS-only artwork baked into the bezel before any live element is drawn.
            renderStmBackdrop(graphics, xPos, yPos);
        }
        if (stmMode.isPzbLzb()) {
            // ICE 4 MFD layout: the target-distance column needs room left of the dial, so
            // the baked dial art is moved right; needle and marker follow it (no kph plate).
            renderLzbDialShift(graphics, xPos, yPos, zoom);
        }
        int dialShift = stmMode.isPzbLzb() ? Lzb.DIAL_SHIFT : 0;

        // Render the speedometer needle
        posestack.pushPose();
        posestack.translate(xPos + 145 + dialShift, yPos + 125, 0);

        // STM systems (PZB/LZB, TVM430, CBTC) are metric only: their dials always use km/h,
        // whatever the ETCS unit preference is.
        boolean useMph = stmMode.isEtcs() && RealismConfig.CLIENT.ETCSMPH.get();
        float rotationRadians = ETCStools.calculateNeedleRotation(train.speed, useMph) * (float)(Math.PI / 180);
        posestack.mulPose(Axis.ZP.rotation(rotationRadians));
        posestack.translate(-24, -89, 0);

        // Render the image
        RenderSystem.setShaderTexture(0, new ResourceLocation("realism:textures/etcshand.png"));
        graphics.blit(new ResourceLocation("realism:textures/etcshand.png"),
                0, 0,   // screen position
                0, 0,         // texture position (top left of texture)
                49, 112,   // width and height to render
                49, 112);
        posestack.popPose();
        // Show the current speed at the needle hub, like the CBTC dial.
        double hubSpeedKmh = Math.abs(train.speed * 20.0 * 3.6);
        if (useMph) {
            hubSpeedKmh *= 0.621371192;
        }
        ETCStools.renderSpeedReadout(graphics, Minecraft.getInstance().font,
                xPos + 145 + dialShift, yPos + 125, hubSpeedKmh);
        //Render the speedometer label (not in LZB mode: the ICE 4 MFD has no kph/mph plate)
        if (!stmMode.isPzbLzb()) {
            posestack.pushPose();
            posestack.translate(xPos + 21 + dialShift, yPos + 221, 0);
            if(useMph) {
                RenderSystem.setShaderTexture(0, new ResourceLocation("realism:textures/mph.png"));
                graphics.blit(new ResourceLocation("realism:textures/mph.png"),
                        0, 0,   // screen position
                        0, 0,         // texture position (top left of texture)
                        27, 15,   // width and height to render
                        27, 15);

            }
            else {
                RenderSystem.setShaderTexture(0,new ResourceLocation("realism:textures/kph.png"));
                graphics.blit(new ResourceLocation("realism:textures/kph.png"),
                        0, 0,   // screen position
                        0, 0,         // texture position (top left of texture)
                        27, 15,   // width and height to render
                        27, 15);
            }
            posestack.popPose();
        }
        // Play info sound when a new route is detected
        if (pendingBeepSound) {
            Minecraft mc = Minecraft.getInstance();
            Level level = mc.level;
            if (level != null) {
                playBeepSound();
            }
            pendingBeepSound = false;
        }

        //graphics.drawString(mc.font,String.valueOf((int)train.speed*20*3.6),xPos + 156,yPos+124,0x294A6DFF);

        if (stmMode.isEtcs()) {
            // Render ETCS limits display and the native ETCS supervision elements
            renderETCSlimits(graphics, posestack, xPos + 10, yPos + 10);
            renderEtcsModeElements(graphics, posestack, xPos, yPos, zoom);
        } else {
            renderStmModeElements(graphics, posestack, xPos, yPos, zoom, stmMode);
        }
        renderStmButton(graphics, xPos, yPos, stmMode);
        if (routeSettingsOpen) {
            renderRouteSettings(graphics, xPos, yPos);
        }
        updateWarningLoop();
        posestack.popPose();
    }

    /** The active STM / train control system of this train; OFF means native ETCS. */
    private StmMode activeStmMode() {
        return currentTrainSettings().stmMode;
    }

    /** Public accessor for the focused cab screen, which swaps its soft-key layout per system. */
    public StmMode getActiveStmMode() {
        return activeStmMode();
    }

    /**
     * Live CBTC DMI (附件A of the urban rail signalling standard). The whole screen including
     * the bottom menu bar is drawn by {@link Cbtc}; this method only feeds it the shared ETCS
     * braking-curve data clamps to the 160 km/h CBTC ceiling.
     */
    private void renderCbtcMode(GuiGraphics graphics, int xPos, int yPos) {
        double actualSpeed = cbtcDisplaySpeedKmh();
        double limit = Cbtc.clampLimit(speedLimit);
        double recommended = Cbtc.recommendedSpeed(limit);

        // CBTC overspeed warning tone starts only above the permitted speed limit (not above the
        // recommended speed); the mod never applies the brakes itself.
        if (actualSpeed > limit) {
            startWarningLoop();
        } else {
            stopWarningLoop();
        }

        Minecraft mc = Minecraft.getInstance();
        String destination = "";
        if (mc.player != null) {
            RouteGuidance guidance = RouteGuidanceManager.getClient(mc.player.getUUID());
            if (guidance != null && guidance.hasDestination()) {
                destination = guidance.destinationName;
            }
        }
        long dayTime = mc.level != null ? mc.level.getDayTime() : 0L;
        Cbtc.render(graphics, xPos, yPos, actualSpeed, limit, deadReckoned(distanceToSignal),
                destination, cachedNextStation, dayTime, routeSettingsOpen || cbtcMenuOpen,
                isCbtcAtoEnabled(), isCbtcShowSchematicEnabled(), cachedSchematic,
                shortestStoppingDistanceM(actualSpeed));
    }

    /**
     * Shortest distance (metres) the train still needs to stop from the given speed: full
     * emergency braking at the same maximum deceleration the ETCS/CBTC braking curve assumes
     * ({@code acceleration() * 2 * 400}). Drawn as the safe-stop light band on the schematic.
     */
    private double shortestStoppingDistanceM(double speedKmh) {
        if (train == null) return Double.NaN;
        double deceleration = train.acceleration() * 2.0 * 400.0;
        if (!(deceleration > 0.0)) return Double.NaN;
        double speedMs = Math.max(0.0, speedKmh) / 3.6;
        return speedMs * speedMs / (2.0 * deceleration);
    }

    /**
     * CBTC dial speed in km/h. The server-synced actual speed is extrapolated between packets
     * (Create only pushes the client-side train speed every few ticks) and then smoothed each
     * frame, so under ATO the needle moves with the real acceleration instead of lagging or
     * stepping behind the slower client-side speed updates.
     */
    private double cbtcDisplaySpeedKmh() {
        long now = System.currentTimeMillis();
        double target;
        if (syncedSpeedKmh >= 0 && syncedSpeedTimeMs > 0) {
            double ageS = Math.max(0.0, Math.min(0.35, (now - syncedSpeedTimeMs) / 1000.0));
            double accelKmhPerS = 0.0;
            if (previousSyncedSpeedKmh >= 0 && syncedSpeedTimeMs > previousSyncedSpeedTimeMs) {
                double intervalS = (syncedSpeedTimeMs - previousSyncedSpeedTimeMs) / 1000.0;
                if (intervalS > 0.0 && intervalS < 2.0) {
                    accelKmhPerS = (syncedSpeedKmh - previousSyncedSpeedKmh) / intervalS;
                    accelKmhPerS = Math.max(-160.0, Math.min(160.0, accelKmhPerS));
                }
            }
            target = syncedSpeedKmh + accelKmhPerS * ageS;
        } else {
            target = train == null ? 0.0 : Math.abs(train.speed * 20.0 * 3.6);
        }
        target = Math.max(0.0, Math.min(Cbtc.MAX_SPEED_KMH, target));
        double dt = lastSpeedRenderMs == 0 ? 0.016
                : Math.max(0.0, Math.min(0.25, (now - lastSpeedRenderMs) / 1000.0));
        lastSpeedRenderMs = now;
        double alpha = 1.0 - Math.exp(-dt / SPEED_SMOOTH_TIME_S);
        renderedSpeedKmh += (target - renderedSpeedKmh) * alpha;
        return renderedSpeedKmh;
    }

    /** CBTC's own settings menu overlay; independent from the ETCS settings pages. */
    private void renderCbtcMenu(GuiGraphics graphics, int xPos, int yPos) {
        TrainSettings settings = currentTrainSettings();
        boolean movingBlock = settings != null && settings.cbtcMovingBlock;
        boolean marginAuto = settings == null || settings.cbtcMarginM <= 0;
        double effectiveMargin = MovingBlock.marginFor(train);
        double autoMargin = MovingBlock.autoMargin(train);
        Cbtc.renderMenu(graphics, Minecraft.getInstance().font, xPos, yPos, movingBlock,
                effectiveMargin, marginAuto, autoMargin, isCbtcShowSchematicEnabled(), cbtcMenuIndex,
                cbtcMarginEditing, cbtcMarginDraft);
    }

    /** Native ETCS DMI elements (STM OFF). */
    private void renderEtcsModeElements(GuiGraphics graphics, PoseStack posestack, int xPos, int yPos, int zoom) {
        if (isEtcsLevel3Active(StmMode.OFF)) {
            renderEtcsLevel3Cell(graphics, xPos, yPos);
        }
        if (!routeSettingsOpen) {
            renderOverviewItems(graphics, xPos, yPos, zoom);
            renderTurnMarkers(graphics, xPos, yPos, zoom);
        }
        renderBrakingCurve(graphics, posestack, xPos - 12, yPos + 5);
        // Yellow diamond: cruise speed set by Create's scroll-wheel throttle, sitting on the
        // dial rim just outside the braking arc. Follows the mph/kmh preference of the dial.
        ETCStools.renderCruiseMarker(graphics, xPos + 145f, yPos + 124f,
                ETCStools.cruiseSpeedKmh(train), RealismConfig.CLIENT.ETCSMPH.get());
        renderGuidanceCells(graphics, xPos, yPos);
        renderMessages(graphics, xPos, yPos);
        renderTargetPanel(graphics, posestack, xPos, yPos);
    }

    /**
     * ETCS Hybrid L3 level indication: blanks the "2" and white bar baked into the bezel
     * texture and draws "3" with the same bar in the level cell (texture x11-59, y245-281).
     */
    private void renderEtcsLevel3Cell(GuiGraphics graphics, int xPos, int yPos) {
        graphics.fill(xPos + 11, yPos + 245, xPos + 60, yPos + 282, DMI_BG);
        graphics.fill(xPos + 13, yPos + 261, xPos + 50, yPos + 268, 0xFFF2F2FA);
        Font font = Minecraft.getInstance().font;
        String digit = "3";
        int x = Math.round(31f - font.width(digit) / 2f);
        graphics.drawString(font, digit, xPos + x, yPos + 252, 0xFFF2F2FA, false);
    }

    /**
     * STM systems (PZB/LZB, TVM430, ...) share the DMI bezel but not the ETCS supervision
     * art: there is no speed arc and no planning area. Only the speedometer (drawn in
     * {@link #renderDMI}), the message window and the STM mode indicator are shown.
     */
    private void renderStmModeElements(GuiGraphics graphics, PoseStack posestack, int xPos, int yPos, int zoom,
                                       StmMode mode) {
        if (mode == StmMode.STM_FRANCE) {
            renderTvm430(graphics, xPos, yPos);
        } else if (mode.isPzbLzb()) {
            renderLzb(graphics, xPos, yPos);
        } else {
            // STM systems without their own supervision do not use the ETCS warning loop.
            stopWarningLoop();
        }
        renderStmModeIndicator(graphics, xPos, yPos, mode);
        // Message window stays in the same place as on ETCS (x61-243, y246-353) for every STM.
        renderMessages(graphics, xPos, yPos);
        // The target station panel sits below the blanked planning area and is not ETCS-only
        // supervision art: keep the destination / next-station info visible in STM modes.
        renderTargetPanel(graphics, posestack, xPos, yPos);
    }

    // ------------------------------------------------------------------ LZB (STM PZB/LZB)

    /**
     * LZB supervision on the ETCS bezel, laid out like the ICE 4 MFD: target-distance column
     * left of the dial (dial art shifted right by {@link Lzb#DIAL_SHIFT}), big slanted yellow
     * target speed under the dial, a single red Vsoll triangle on the dial rim and the yellow
     * diamond cruise marker (scroll-wheel throttle) at the dial rim's outer ring. There is
     * no outer speed arc in LZB mode. Overspeed only warns unless AFB brake intervention is engaged.
     */
    private void renderLzb(GuiGraphics graphics, int xPos, int yPos) {
        double actualSpeed = Math.abs(train.speed * 20.0 * 3.6);
        double allowed = Math.max(0.0, speedLimit);
        double currentMax = Lzb.currentMaxKmh(cachedSpeedLimits);
        Lzb.Target target = Lzb.target(currentMax, deadReckoned(distanceToSignal), cachedSpeedLimits);

        // G lamp: only lit while a deceleration warning is active (ETCS braking curve is
        // yellow/red - curve running down or approaching the warning braking distance);
        // with no warning (curve steady, ETCS limit shown white/grey) the lamp stays off even
        // when running close to the limit. Blinking = decelerate immediately / overspeed,
        // steady = deceleration coming up or in progress.
        boolean approachingBrakingZone = deadReckoned(distanceToSignal) <= (cachedWarningBrakingDist * 1.5) + 100;
        Lzb.GState gLamp = Lzb.gLamp(actualSpeed, allowed, cachedCurveIsDropping, approachingBrakingZone);
        if (gLamp == Lzb.GState.FLASHING) {
            startWarningLoop();
        } else {
            stopWarningLoop();
        }

        Lzb.renderAllowedMarker(graphics, xPos, yPos, allowed);
        // Yellow diamond: cruise speed (scroll-wheel throttle) on the shifted dial rim,
        // metric only; it stays visible alongside the red allowed-speed triangle.
        ETCStools.renderCruiseMarker(graphics, xPos + 145 + Lzb.DIAL_SHIFT, yPos + 124f,
                ETCStools.cruiseSpeedKmh(train), false);
        Lzb.render(graphics, Minecraft.getInstance().font, xPos, yPos, allowed, target, gLamp);
    }

    /**
     * Moves the dial art baked into the ETCS bezel to the right by {@link Lzb#DIAL_SHIFT}:
     * blanks the original dial rect and blits the same region of the zoom texture at the
     * shifted position. The copied rect is x41-247 (the whole dial art, including the tick
     * tips at x41-43 on the left) and lands on x57-263, so the divider at x277 and the
     * blanked planning area (x280-491) stay untouched.
     */
    private void renderLzbDialShift(GuiGraphics graphics, int xPos, int yPos, int zoom) {
        ResourceLocation tex = new ResourceLocation(String.format("realism:textures/etcszoom%d.png", zoom));
        int sx = Lzb.DIAL_SRC_X, sy = Lzb.DIAL_SRC_Y, sw = Lzb.DIAL_SRC_W, sh = Lzb.DIAL_SRC_H;
        graphics.fill(xPos + sx, yPos + sy, xPos + sx + sw, yPos + sy + sh, DMI_BG);
        graphics.blit(tex, xPos + sx + Lzb.DIAL_SHIFT, yPos + sy, sx, sy, sw, sh, 536, 401);
    }

    // ------------------------------------------------------------------ TVM430 (STM France)

    private static final int TVM_CENTER_X = 385;
    private static final int TVM_CENTER_Y = 120;
    private static final int TVM_DIGIT_SPACING = 58;
    private static final long TVM_FLASH_HALF_PERIOD_MS = 450;
    /** Last displayed TVM speed, used to play the indication-change tone. */
    private int lastTvmSpeed = -1;

    /**
     * TVM430 cab indication on the right-hand panel (one row of three digits, speed
     * ladder 320..000). Overspeed raises the audible warning; with AFB engaged it also
     * triggers maximum braking.
     */
    private void renderTvm430(GuiGraphics graphics, int xPos, int yPos) {
        double maxDecel = train.acceleration() * 2f * 400;
        double distance = deadReckoned(distanceToSignal);
        double lineLimit = Tvm430.currentLineLimitKmh(cachedSpeedLimits);
        Tvm430.Indication indication = Tvm430.evaluate(distance, maxDecel, lineLimit);

        double actualSpeed = Math.abs(train.speed * 20.0 * 3.6);
        double allowedSpeed = Math.min(lineLimit, Tvm430.allowedSpeedKmh(distance, maxDecel));
        if (Tvm430.isOverspeed(actualSpeed, allowedSpeed)) {
            startWarningLoop();
        } else {
            stopWarningLoop();
        }

        if (lastTvmSpeed != -1 && lastTvmSpeed != indication.speed()) {
            playBeepSound();
        }
        lastTvmSpeed = indication.speed();

        // Yellow diamond: cruise speed (scroll-wheel throttle) on the dial rim. Drawn before
        // the flashing check below so it stays fixed while the indication blinks.
        ETCStools.renderCruiseMarker(graphics, xPos + 145f, yPos + 124f,
                ETCStools.cruiseSpeedKmh(train), false);

        boolean visible = !indication.flashing()
                || ((System.currentTimeMillis() / TVM_FLASH_HALF_PERIOD_MS) & 1L) == 0L;
        if (!visible) return;

        Font font = Minecraft.getInstance().font;
        String text = String.format("%03d", indication.speed());
        int baseX = xPos + TVM_CENTER_X;
        int cy = yPos + TVM_CENTER_Y;

        if (indication.kind() == Tvm430.Kind.STOP) {
            // Red cells, white diamond badges, black "000".
            for (int i = 0; i < 3; i++) {
                int cx = baseX + (i - 1) * TVM_DIGIT_SPACING;
                fillRoundedRect(graphics, cx - 24, cy - 25, cx + 24, cy + 25, 6, 0xFFD62828);
                fillDiamond(graphics, cx, cy, 21, 0xFFF2F2FA);
                drawTvmDigit(graphics, font, text.charAt(i), cx, cy, 3.0f, 0xFF05070A);
            }
            return;
        }

        boolean lineSpeed = indication.kind() == Tvm430.Kind.LINE;
        for (int i = 0; i < 3; i++) {
            int cx = baseX + (i - 1) * TVM_DIGIT_SPACING;
            if (lineSpeed) {
                // Green badge, black digits: line speed.
                fillRoundedRect(graphics, cx - 20, cy - 23, cx + 20, cy + 23, 6, 0xFF35E05A);
                drawTvmDigit(graphics, font, text.charAt(i), cx, cy, 3.6f, 0xFF05070A);
            } else {
                // White diamond badge, black digit: warning.
                fillDiamond(graphics, cx, cy, 24, 0xFFF2F2FA);
                drawTvmDigit(graphics, font, text.charAt(i), cx, cy, 3.5f, 0xFF05070A);
            }
        }
    }

    /** Chamfered rectangle approximating the rounded badge of the TVM display. */
    private static void fillRoundedRect(GuiGraphics graphics, int x0, int y0, int x1, int y1, int r, int color) {
        graphics.fill(x0 + r, y0, x1 - r, y1, color);
        graphics.fill(x0, y0 + r, x1, y1 - r, color);
        graphics.fill(x0 + 2, y0 + 2, x1 - 2, y1 - 2, color);
    }

    /** Filled diamond (square rotated 45 degrees) with the given half-diagonal radius. */
    private static void fillDiamond(GuiGraphics graphics, int cx, int cy, int radius, int color) {
        float half = radius / (float) Math.sqrt(2.0);
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(cx, cy, 0f);
        pose.mulPose(Axis.ZP.rotationDegrees(45f));
        graphics.fill(Math.round(-half), Math.round(-half), Math.round(half), Math.round(half), color);
        pose.popPose();
    }

    /** Draws one TVM digit centered on (cx, cy) at the given scale. */
    private static void drawTvmDigit(GuiGraphics graphics, Font font, char digit, int cx, int cy,
                                     float scale, int color) {
        String text = String.valueOf(digit);
        float width = font.width(text) * scale;
        float height = font.lineHeight * scale;
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(cx - width / 2f, cy - height / 2f, 0f);
        pose.scale(scale, scale, 1f);
        graphics.drawString(font, text, 0, 0, color, false);
        pose.popPose();
    }

    /**
     * Blanks the ETCS-only artwork baked into the zoom textures: the planning area (distance
     * scale, labels and blue speed profile band) and the ETCS mode indications (level cell,
     * STM symbol cell, and the oval supervision icon beside the dial). Texture units.
     */
    private void renderStmBackdrop(GuiGraphics graphics, int xPos, int yPos) {
        // Planning area: right of the divider at x277-279, below the top bezel frame.
        graphics.fill(xPos + 280, yPos + 10, xPos + 491, yPos + 250, DMI_BG);
        // ETCS level cell ("2" + bar) and the STM symbol cell below it (x11-59).
        graphics.fill(xPos + 11, yPos + 245, xPos + 60, yPos + 282, DMI_BG);
        graphics.fill(xPos + 11, yPos + 283, xPos + 60, yPos + 319, DMI_BG);
        // Oval supervision icon cell at the right end of the row under the dial.
        graphics.fill(xPos + 243, yPos + 216, xPos + 277, yPos + 242, DMI_BG);
    }

    /**
     * Draws the two-line "STM" / system-name indicator inside the first mode cell
     * (x11-59, y245-281); the cell below stays blank. PZB/LZB uses its own
     * "PZB" + diagonal + "LZB" layout.
     */
    private void renderStmModeIndicator(GuiGraphics graphics, int xPos, int yPos, StmMode mode) {
        if (mode.isPzbLzb()) {
            renderStmPzbLzbIndicator(graphics, xPos, yPos);
            return;
        }
        String top = mode.indicatorTop();
        String bottom = mode.indicatorBottom();
        boolean hasTop = top != null && !top.isEmpty();
        boolean hasBottom = bottom != null && !bottom.isEmpty();
        if (!hasTop && !hasBottom) return;

        Font font = Minecraft.getInstance().font;
        int wTop = hasTop ? font.width(top) : 0;
        int wBottom = hasBottom ? font.width(bottom) : 0;
        int widest = Math.max(wTop, wBottom);
        if (widest <= 0) return;

        final int cellX = xPos + 11, cellY = yPos + 245, cellW = 49, cellH = 37;
        final int gap = 2;
        int lines = (hasTop && hasBottom) ? 2 : 1;
        int baseHeight = lines * font.lineHeight + (lines - 1) * gap;
        // Both lines share one scale: keep the widest line inside the cell width and the
        // whole block inside the cell height (long names such as "France" shrink to fit).
        float scale = Math.min(2f, (cellW - 6f) / widest);
        scale = Math.min(scale, (cellH - 4f) / baseHeight);

        float y = cellY + (cellH - baseHeight * scale) / 2f;
        if (hasTop) y = drawStmIndicatorLine(graphics, font, top, cellX, cellW, y, scale, gap);
        if (hasBottom) drawStmIndicatorLine(graphics, font, bottom, cellX, cellW, y, scale, gap);
    }

    /**
     * PZB/LZB mode indicator in the first mode cell: "PZB" toward the upper left,
     * "LZB" toward the lower right, and a thin diagonal rising left-to-right between them.
     */
    private void renderStmPzbLzbIndicator(GuiGraphics graphics, int xPos, int yPos) {
        final String top = "PZB";
        final String bottom = "LZB";
        Font font = Minecraft.getInstance().font;
        int widest = Math.max(font.width(top), font.width(bottom));
        if (widest <= 0) return;

        final int cellX = xPos + 11, cellY = yPos + 245, cellW = 49, cellH = 37;
        final int slashGap = 4;
        int baseHeight = font.lineHeight * 2 + slashGap;
        // Keep a clear margin inside the cell (about the same text height as "STM / France").
        float scale = Math.min(2f, (cellW - 14f) / widest);
        scale = Math.min(scale, (cellH - 10f) / baseHeight);

        float blockH = baseHeight * scale;
        float topY = cellY + (cellH - blockH) / 2f;
        drawStmIndicatorLineAt(graphics, font, top, cellX + cellW * 0.36f, topY, scale);

        float gapTop = topY + font.lineHeight * scale;
        float gapBottom = gapTop + slashGap * scale;
        float slashX0 = cellX + cellW * 0.18f;
        float slashX1 = cellX + cellW * 0.82f;
        int thickness = Math.max(1, Math.round(scale * 0.75f));
        int slashLen = Math.max(1, Math.round(slashX1 - slashX0));
        int xStart = Math.round(slashX0);
        for (int px = 0; px < slashLen; px++) {
            float t = px / (float) Math.max(1, slashLen - 1);
            float centerY = gapBottom + (gapTop - gapBottom) * t;
            int y0 = Math.round(centerY - thickness / 2f);
            graphics.fill(xStart + px, y0, xStart + px + 1, y0 + thickness, 0xFFF2F2FA);
        }

        float bottomY = topY + (font.lineHeight + slashGap) * scale;
        drawStmIndicatorLineAt(graphics, font, bottom, cellX + cellW * 0.64f, bottomY, scale);
    }

    /** Draws one horizontally centered line at the given center x. */
    private static void drawStmIndicatorLineAt(GuiGraphics graphics, Font font, String text,
                                               float centerX, float y, float scale) {
        float width = font.width(text) * scale;
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(centerX - width / 2f, y, 0f);
        pose.scale(scale, scale, 1f);
        graphics.drawString(font, text, 0, 0, 0xFFF2F2FA, false);
        pose.popPose();
    }

    /** Draws one centered line and returns the top y of the next line. */
    private static float drawStmIndicatorLine(GuiGraphics graphics, Font font, String text,
                                              int cellX, int cellW, float y, float scale, int gap) {
        float width = font.width(text) * scale;
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(cellX + (cellW - width) / 2f, y, 0f);
        pose.scale(scale, scale, 1f);
        graphics.drawString(font, text, 0, 0, 0xFFF2F2FA, false);
        pose.popPose();
        return y + (font.lineHeight + gap) * scale;
    }

    /** STM soft key on the bottom bezel: amber plus a lamp when an STM module is active. */
    private void renderStmButton(GuiGraphics graphics, int xPos, int yPos, StmMode mode) {
        boolean active = mode != StmMode.OFF;
        Font font = Minecraft.getInstance().font;
        String label = "STM";
        graphics.drawString(font, label, xPos + 265 + (53 - font.width(label)) / 2,
                yPos + 368, active ? 0xFFFFB300 : 0xFFD6D9DF, false);
        if (active) {
            graphics.fill(xPos + 307, yPos + 360, xPos + 312, yPos + 365, 0xFFFFB300);
        }
    }

    /**
     * Route validity lamp beside the kph/mph label (cell x123-150): amber while a change is
     * pending, green once the server confirmed the route. All other cells stay dark.
     */
    private void renderGuidanceCells(GuiGraphics graphics, int xPos, int yPos) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        RouteGuidance guidance = RouteGuidanceManager.getClient(mc.player.getUUID());
        if (!guidance.hasDestination()) return;

        int lamp = RouteGuidanceManager.isClientPending(mc.player.getUUID()) ? 0xFFFFB300 : 0xFF40C060;
        graphics.fill(xPos + 131, yPos + 224, xPos + 142, yPos + 235, lamp);
    }

    /**
     * Turn ticks on the route overview: large amber chevrons in the left gutter of the strip,
     * at the live scale position of the next turn, dim chevron for the one after.
     * No distance text. Skipped beyond the scale range.
     */
    private void renderTurnMarkers(GuiGraphics graphics, int xPos, int yPos, int zoom) {
        double max = 4000.0 / zoom;
        renderTurnMarker(graphics, xPos, yPos, zoom, max, cachedTurnDir, cachedTurnDistance, true);
        renderTurnMarker(graphics, xPos, yPos, zoom, max, cachedTurn2Dir, cachedTurn2Distance, false);
    }

    private void renderTurnMarker(GuiGraphics graphics, int xPos, int yPos, int zoom, double max,
                                  RouteTurnFinder.TurnDir dir, double distance, boolean primary) {
        if (dir != RouteTurnFinder.TurnDir.LEFT && dir != RouteTurnFinder.TurnDir.RIGHT) return;
        double d = deadReckoned(distance);
        if (d < 0 || d > max) return;
        int pixelPos = calculateDistancePixelPosition(d, zoom);
        String arrow = dir == RouteTurnFinder.TurnDir.LEFT ? "<" : ">";
        int color = primary ? 0xFFFFB300 : 0xFF9A7300;

        Font font = Minecraft.getInstance().font;
        PoseStack pose = graphics.pose();
        pose.pushPose();
        // Left gutter of the route overview, vertically centered on the marker position.
        pose.translate(xPos + 356, yPos + 235 - pixelPos - 9, 0f);
        pose.scale(2f, 2f, 1f);
        graphics.drawString(font, arrow, 0, 0, color, false);
        pose.popPose();
    }

    /**
     * Onboard message window (message block x61-243, y246-353): severity-colored border,
     * HH:MM timestamp and wrapped text of the newest queued message. Dark when empty.
     */
    private void renderMessages(GuiGraphics graphics, int xPos, int yPos) {
        renderMessages(graphics, xPos, yPos, 61, 246, 243, 353);
    }

    /** Message window inside the explicit panel rect (x0,y0)-(x1,y1), relative to the DMI origin. */
    private void renderMessages(GuiGraphics graphics, int xPos, int yPos, int rx0, int ry0, int rx1, int ry1) {
        ETCSMessages.Entry entry = ETCSMessages.current();
        if (entry == null) return;

        int x0 = xPos + rx0;
        int y0 = yPos + ry0;
        int x1 = xPos + rx1;
        int y1 = yPos + ry1;
        int border = entry.severity().border;
        graphics.fill(x0, y0, x1, y0 + 1, border);
        graphics.fill(x0, y1 - 1, x1, y1, border);
        graphics.fill(x0, y0, x0 + 1, y1, border);
        graphics.fill(x1 - 1, y0, x1, y1, border);

        Font font = Minecraft.getInstance().font;
        graphics.drawString(font, entry.time(), x0 + 6, y0 + 6, 0xFF9AA0AA, false);
        var lines = font.split(Component.literal(entry.text()), x1 - x0 - 12);
        int y = y0 + 22;
        for (int i = 0; i < Math.min(3, lines.size()); i++) {
            graphics.drawString(font, lines.get(i), x0 + 6, y, 0xFFFFFFFF, false);
            y += 12;
        }
        int archived = ETCSMessages.archiveCount();
        if (archived > 1) {
            String more = ETCSMessages.displayPosition() + "/" + archived;
            graphics.drawString(font, more, x1 - 6 - font.width(more), y1 - 14, 0xFF9AA0AA, false);
        }
    }

    /**
     * Target station panel under the route overview (x285-430, y255-355): station name,
     * live distance countdown and next-turn countdown. Dark when no destination is set.
     * Distances are dead-reckoned from the last sync using current speed.
     */
    private void renderTargetPanel(GuiGraphics graphics, PoseStack posestack, int xPos, int yPos) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || cachedDistToDestination < 0) return;
        RouteGuidance guidance = RouteGuidanceManager.getClient(mc.player.getUUID());
        if (!guidance.hasDestination()) return;

        Font font = mc.font;
        String name = guidance.destinationName;
        while (name.length() > 1 && font.width(name + "...") > 128) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.length() < guidance.destinationName.length()) name += "...";
        graphics.drawString(font, name, xPos + 291, yPos + 261, 0xFFFFB300, false);

        posestack.pushPose();
        posestack.translate(xPos + 291, yPos + 283, 0);
        posestack.scale(1.6f, 1.6f, 1.6f);
        graphics.drawString(font, formatDistance(deadReckoned(cachedDistToDestination)), 0, 0, 0xFFFFFFFF, false);
        posestack.popPose();

        if (cachedTurnDir == RouteTurnFinder.TurnDir.LEFT || cachedTurnDir == RouteTurnFinder.TurnDir.RIGHT) {
            String arrow = cachedTurnDir == RouteTurnFinder.TurnDir.LEFT ? "<" : ">";
            graphics.drawString(font, arrow + " " + formatDistance(deadReckoned(cachedTurnDistance)),
                    xPos + 291, yPos + 322, 0xFFFFB300, false);
        }
    }

    /** Distance minus travel since the last sync, so the countdown stays live between packets. */
    private double deadReckoned(double syncedDistance) {
        if (syncedDistance < 0 || train == null) return syncedDistance;
        double speedMs = Math.abs(train.speed) * 20.0;
        double elapsed = (System.currentTimeMillis() - lastUpdateTime) / 1000.0;
        return Math.max(0, syncedDistance - speedMs * Math.min(elapsed, 5));
    }

    private static String formatDistance(double meters) {
        if (meters < 0) return "--";
        if (meters < 1000) return (int) meters + " m";
        return String.format("%.1f km", meters / 1000.0);
    }

    // ------------------------------------------------------------------ DMI settings pages

    /** Opens the in-DMI route guidance settings, replacing the route overview. */
    public void openRouteSettings() {
        cancelLevel3Pending();
        closeCbtcMenu();
        routeSettingsOpen = true;
        routeSettingsPage = 0;
        routeSettingsIndex = 0;
    }

    /** Opens the train settings page in the same right-hand panel as route guidance. */
    public void openTrainSettingsPage() {
        cancelLevel3Pending();
        closeCbtcMenu();
        TrainSettings current = currentTrainSettings();
        trainSettingsDraft = current != null ? current.copy() : new TrainSettings();
        trainSettingsEditing = false;
        routeSettingsOpen = true;
        routeSettingsPage = 2;
        routeSettingsIndex = 0;
    }

    /** Opens the STM / train control system switch page, highlighting the active mode. */
    public void openStmSettingsPage() {
        cancelLevel3Pending();
        closeCbtcMenu();
        routeSettingsOpen = true;
        routeSettingsPage = STM_PAGE;
        routeSettingsIndex = Math.max(0, activeStmMode().ordinal());
    }

    public void closeRouteSettings() {
        routeSettingsOpen = false;
        routeSettingsPage = 0;
        trainSettingsEditing = false;
        trainSettingsDraft = null;
    }

    public boolean isRouteSettingsOpen() {
        return routeSettingsOpen;
    }

    public boolean isRouteStationListOpen() {
        return routeSettingsOpen && routeSettingsPage == 1;
    }

    public boolean isTrainSettingsEditing() {
        return routeSettingsOpen && routeSettingsPage == 2 && trainSettingsEditing;
    }

    /** Moves the menu/list selection (negative = up, positive = down), wrapping at the ends. */
    public void routeSettingsMove(int delta) {
        if (!routeSettingsOpen) return;
        if (routeSettingsPage == 2) {
            trainSettingsMove(delta);
            return;
        }
        if (routeSettingsPage == STM_PAGE) {
            routeSettingsIndex = Math.floorMod(routeSettingsIndex + delta, StmMode.values().length);
            return;
        }
        int size = routeSettingsPage == 0 ? ROUTE_MENU_ITEMS : routeSettingsFiltered.size();
        if (size <= 0) return;
        routeSettingsIndex = Math.floorMod(routeSettingsIndex + delta, size);
        ensureRouteSettingsVisible();
    }

    /** ENTER on the focused screen: open the station list, clear the route, or apply a station. */
    public void routeSettingsAccept() {
        if (!routeSettingsOpen) return;
        if (routeSettingsPage == STM_PAGE) {
            stmSettingsAccept();
            return;
        }
        if (routeSettingsPage == 2) {
            trainSettingsAccept();
            return;
        }
        if (routeSettingsPage == 0) {
            if (routeSettingsIndex == 0) {
                routeSettingsStations = availableStations();
                routeSettingsQuery = "";
                routeSettingsFiltered = routeSettingsStations;
                RouteGuidance guidance = currentGuidance();
                int current = guidance == null ? -1 : routeSettingsFiltered.indexOf(guidance.destinationName);
                routeSettingsIndex = Math.max(0, current);
                routeSettingsScroll = 0;
                routeSettingsPage = 1;
                ensureRouteSettingsVisible();
            } else if (routeSettingsIndex == 1) {
                applyRouteDestination("");
            } else {
                closeRouteSettings();
            }
            return;
        }
        if (routeSettingsFiltered.isEmpty()) return;
        applyRouteDestination(routeSettingsFiltered.get(routeSettingsIndex));
        closeRouteSettings();
    }

    /** Typing on the station list filters it. */
    public void routeSettingsType(char codePoint) {
        if (!isRouteStationListOpen() || Character.isISOControl(codePoint)) return;
        appendRouteSettingsQuery(String.valueOf(codePoint));
    }

    /** Inserts an IME-committed string or clipboard paste into the station search box. */
    public void routeSettingsTypeText(String text) {
        if (!isRouteStationListOpen() || text == null || text.isEmpty()) return;
        appendRouteSettingsQuery(text);
    }

    private void appendRouteSettingsQuery(String text) {
        StringBuilder clean = new StringBuilder();
        text.codePoints().forEach(cp -> {
            if (!Character.isISOControl(cp)) clean.appendCodePoint(cp);
        });
        if (clean.isEmpty()) return;
        String addition = clean.toString();
        int room = 64 - routeSettingsQuery.length();
        if (room <= 0) return;
        if (addition.length() > room) {
            int cut = room;
            while (cut > 0 && Character.isLowSurrogate(addition.charAt(cut))) cut--;
            addition = addition.substring(0, cut);
        }
        if (addition.isEmpty()) return;
        routeSettingsQuery += addition;
        refilterStations();
    }

    public void routeSettingsBackspace() {
        if (!isRouteStationListOpen() || routeSettingsQuery.isEmpty()) return;
        int end = routeSettingsQuery.length();
        int start = end - 1;
        if (start > 0 && Character.isLowSurrogate(routeSettingsQuery.charAt(start))
                && Character.isHighSurrogate(routeSettingsQuery.charAt(start - 1))) {
            start--;
        }
        routeSettingsQuery = routeSettingsQuery.substring(0, start);
        refilterStations();
    }

    private void refilterStations() {
        String query = routeSettingsQuery.toLowerCase(Locale.ROOT).trim();
        if (query.isEmpty()) {
            routeSettingsFiltered = routeSettingsStations;
        } else {
            List<String> matches = new ArrayList<>();
            for (String name : routeSettingsStations) {
                if (name.toLowerCase(Locale.ROOT).contains(query)) matches.add(name);
            }
            routeSettingsFiltered = matches;
        }
        routeSettingsIndex = 0;
        routeSettingsScroll = 0;
    }

    private void ensureRouteSettingsVisible() {
        if (routeSettingsPage != 1) return;
        int size = routeSettingsFiltered.size();
        int maxScroll = Math.max(0, size - ROUTE_SETTINGS_ROWS);
        routeSettingsScroll = Math.max(0, Math.min(routeSettingsScroll, maxScroll));
        if (routeSettingsIndex < routeSettingsScroll) {
            routeSettingsScroll = routeSettingsIndex;
        } else if (routeSettingsIndex >= routeSettingsScroll + ROUTE_SETTINGS_ROWS) {
            routeSettingsScroll = routeSettingsIndex - ROUTE_SETTINGS_ROWS + 1;
        }
    }

    // ------------------------------------------------------------------ train settings

    private static TrainSettings currentTrainSettingsFor(Train train) {
        return train instanceof ITrainInterface rtrain ? rtrain.realism$getSettings() : new TrainSettings();
    }

    private TrainSettings currentTrainSettings() {
        return currentTrainSettingsFor(train);
    }

    private List<Integer> trainSettingRows() {
        TrainSettings s = trainSettingsDraft;
        List<Integer> rows = new ArrayList<>();
        rows.add(TS_TILT_MODE);
        rows.add(TS_TILT_DIRECTION);
        if (s != null && s.ts == TrainSettings.tiltSetting.CUSTOM) {
            rows.add(TS_MIN_SPEED);
            rows.add(TS_MAX_TILT);
            rows.add(TS_TILT_INTENSITY);
        }
        rows.add(TS_ACCEL_MODE);
        if (s != null && s.as == TrainSettings.accelerationSetting.CUSTOM) {
            rows.add(TS_ACCEL_VALUE);
        }
        rows.add(TS_AFB);
        return rows;
    }

    private void trainSettingsMove(int delta) {
        List<Integer> rows = trainSettingRows();
        if (rows.isEmpty()) return;
        if (routeSettingsIndex >= rows.size()) routeSettingsIndex = 0;
        if (trainSettingsEditing) {
            adjustTrainSetting(rows.get(routeSettingsIndex), delta);
            return;
        }
        routeSettingsIndex = Math.floorMod(routeSettingsIndex + delta, rows.size());
    }

    private void trainSettingsAccept() {
        List<Integer> rows = trainSettingRows();
        if (rows.isEmpty()) return;
        if (routeSettingsIndex >= rows.size()) routeSettingsIndex = 0;

        if (trainSettingsEditing) {
            trainSettingsEditing = false;
            saveTrainSettings(trainSettingsDraft);
            return;
        }
        if (trainSettingsDraft == null) return;

        int row = rows.get(routeSettingsIndex);
        switch (row) {
            case TS_TILT_MODE -> {
                trainSettingsDraft.ts = nextTiltMode(trainSettingsDraft.ts);
                clampTrainSettingsIndex();
                saveTrainSettings(trainSettingsDraft);
            }
            case TS_ACCEL_MODE -> {
                trainSettingsDraft.as = nextAccelerationMode(trainSettingsDraft.as);
                clampTrainSettingsIndex();
                saveTrainSettings(trainSettingsDraft);
            }
            case TS_TILT_DIRECTION -> {
                trainSettingsDraft.Inside = !trainSettingsDraft.Inside;
                saveTrainSettings(trainSettingsDraft);
            }
            case TS_AFB -> {
                // ETCS L3 cannot run without AFB brake intervention: refuse to switch it off.
                boolean l3Active = activeStmMode().isEtcs()
                        && (trainSettingsDraft.etcsLevel3 || isEtcsLevel3Active(StmMode.OFF));
                if (l3Active && trainSettingsDraft.afbEnabled) {
                    ETCSMessages.push("afb", ETCSMessages.Severity.WARNING,
                            Component.translatable("realism.etcs.msg.afb_locked_l3").getString(), 3000);
                } else {
                    trainSettingsDraft.afbEnabled = !trainSettingsDraft.afbEnabled;
                    saveTrainSettings(trainSettingsDraft);
                    ETCSMessages.push("afb", ETCSMessages.Severity.INFO,
                            Component.translatable(trainSettingsDraft.afbEnabled
                                    ? "realism.etcs.msg.afb_on" : "realism.etcs.msg.afb_off").getString(), 3000);
                }
            }
            case TS_MIN_SPEED, TS_MAX_TILT, TS_TILT_INTENSITY, TS_ACCEL_VALUE ->
                    trainSettingsEditing = true;
            default -> { }
        }
    }

    /** Abandons a numeric edit and reloads the values the train currently has. */
    public void cancelTrainSettingsEdit() {
        if (!trainSettingsEditing) return;
        trainSettingsEditing = false;
        TrainSettings current = currentTrainSettings();
        if (current != null) trainSettingsDraft = current.copy();
    }

    private void clampTrainSettingsIndex() {
        int size = trainSettingRows().size();
        if (size > 0) routeSettingsIndex = Math.min(routeSettingsIndex, size - 1);
    }

    private void adjustTrainSetting(int row, int delta) {
        if (trainSettingsDraft == null || delta == 0) return;
        switch (row) {
            case TS_MIN_SPEED -> trainSettingsDraft.customMinSpeed =
                    clamp(Math.round(trainSettingsDraft.customMinSpeed + delta * 5.0), 0, 300);
            case TS_MAX_TILT -> trainSettingsDraft.customMaxTilt =
                    (float) clamp(Math.round((trainSettingsDraft.customMaxTilt + delta * 0.5) * 10.0) / 10.0, 0, 90);
            case TS_TILT_INTENSITY -> trainSettingsDraft.customTiltIntensity =
                    (float) clamp(Math.round((trainSettingsDraft.customTiltIntensity + delta * 0.1) * 10.0) / 10.0, 0, 20);
            case TS_ACCEL_VALUE -> trainSettingsDraft.customAcceleration =
                    clamp(Math.round((trainSettingsDraft.customAcceleration + delta * 0.1) * 10.0) / 10.0, 0,
                            TrainSettingsLimits.maxCustomAcceleration());
            default -> { }
        }
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static TrainSettings.tiltSetting nextTiltMode(TrainSettings.tiltSetting mode) {
        TrainSettings.tiltSetting[] values = TrainSettings.tiltSetting.values();
        return values[(mode.ordinal() + 1) % values.length];
    }

    private static TrainSettings.accelerationSetting nextAccelerationMode(TrainSettings.accelerationSetting mode) {
        TrainSettings.accelerationSetting[] values = TrainSettings.accelerationSetting.values();
        return values[(mode.ordinal() + 1) % values.length];
    }

    private void saveTrainSettings(TrainSettings settings) {
        if (settings == null || train == null || !(train instanceof ITrainInterface rtrain)) return;
        TrainSettings committed = settings.copy();
        rtrain.realism$setSettings(committed);
        RNetworking.sendToServer(new TrainSettingsSavePacket(committed, train.id));
    }

    // ------------------------------------------------------------------ STM system switch

    private void stmSettingsAccept() {
        StmMode[] modes = StmMode.values();
        if (routeSettingsIndex < 0 || routeSettingsIndex >= modes.length) return;
        applyStmMode(modes[routeSettingsIndex]);
    }

    /**
     * Switches the active train control / STM mode. The choice is stored in the train's
     * settings so it persists and syncs like tilt and acceleration settings.
     */
    private void applyStmMode(StmMode mode) {
        if (!mode.isSelectable()) return;
        if (activeStmMode() != mode) {
            cancelLevel3Pending();
            TrainSettings updated = currentTrainSettings().copy();
            updated.stmMode = mode;
            // ATO is a CBTC function; switching to any other system drops back to manual.
            if (mode != StmMode.CBTC) updated.atoEnabled = false;
            // L3 is native-ETCS session state: any control-system switch drops it back to L2
            // and the driver has to engage it manually again.
            updated.etcsLevel3 = false;
            // AFB is a global train function and stays engaged across system switches.
            saveTrainSettings(updated);
            ETCSMessages.push("stm", ETCSMessages.Severity.INFO,
                    Component.translatable("realism.etcs.msg.stm_mode",
                            Component.translatable(mode.translationKey()).getString()).getString(), 4000);
        }
        closeCbtcMenu();
        closeRouteSettings();
    }

    private void applyCbtcAto(StmMode activeMode, RouteGuidance guidance) {
        if (activeMode != StmMode.CBTC || !isCbtcAtoEnabled()) return;
        // ATO is destination-driven: the guidance route steers the train through junctions and
        // ends in a stop target at the selected station. Without a live route there is nothing
        // to drive to, so drop back to manual instead of cruising unattended.
        if (guidance == null || !guidance.hasDestination() || !guidance.valid
                || guidance.destinationBehindTrain) {
            disengageCbtcAto("realism.etcs.msg.ato_dest_lost");
            return;
        }
        // ATO holds the CBTC recommended speed (limit - 5 km/h) along the transmitted
        // braking curve, and additionally caps it at the speed its own braking can still stop
        // from before the stop target. The transmitted curve is the ETCS supervision curve; its
        // deceleration assumption is higher than the one Create's approachTargetSpeed actually
        // applies, so an ATO following only that curve overruns the target - in moving block it
        // would end up much closer to the train ahead than the safety margin.
        double limit = Cbtc.clampLimit(speedLimit);
        double targetKmh = Math.min(Cbtc.recommendedSpeed(limit), atoReachableSpeedKmh(distanceToSignal));
        // km/h -> blocks/tick (train.speed * 20 * 3.6 is km/h).
        double targetBlocks = targetKmh / 72.0;
        if (!Double.isFinite(targetBlocks) || targetBlocks < 0) targetBlocks = 0;
        double maxBlocks = train.maxSpeed() * Math.max(0.0, Math.min(1.0, train.throttle));
        if (maxBlocks > 0) targetBlocks = Math.min(targetBlocks, maxBlocks);
        // Follow the route's own direction (Create's path search returns a negative distance
        // when the destination lies behind the structural front) rather than the last travel
        // direction: after stopping at a station the speed sign is zero and the stale flag
        // would send ATO the wrong way, e.g. after switching ends / reversing the service.
        double dir = guidance.distanceToDestination < 0 ? -1.0 : 1.0;
        train.targetSpeed = targetBlocks * dir;
        train.manualTick = true;
        train.approachTargetSpeed(1);
    }

    /** Safety factor on ATO's own braking distance, and stand-off kept before the stop target. */
    private static final double ATO_BRAKE_SAFETY = 0.95;
    private static final double ATO_STOP_BUFFER_M = 1.0;

    // ------------------------------------------------------------------ ETCS Hybrid Level 3

    /** True when the train is actually running ETCS Hybrid L3: native ETCS with AFB engaged. */
    private boolean isEtcsLevel3Active(StmMode mode) {
        if (mode != StmMode.OFF) return false;
        TrainSettings settings = currentTrainSettings();
        return settings != null && settings.etcsLevel3 && settings.afbEnabled;
    }

    /**
     * Scan range (metres) for ETCS Hybrid L3: the distance at which the displayed 400 km/h
     * braking curve reaches the ETCS ceiling, plus margin, and never below the LZB range. The
     * default 4000/zoom range is far too short at high speed: the target of a 400 km/h train
     * would only enter the scan long after the curve/AFB could still react to it.
     */
    private double level3ScanRangeM() {
        double maxDecel = train.acceleration() * 2.0 * 400.0;
        if (!(maxDecel > 0.0)) return Lzb.MAX_DISTANCE_M;
        // calculateAllowedSpeed: allowed = 3 * sqrt(1.8 * maxDecel * distance)
        double curveRange = (400.0 * 400.0) / (16.2 * maxDecel);
        return Math.max(Lzb.MAX_DISTANCE_M, curveRange * 1.1 + 500.0);
    }

    /**
     * Click on the DMI level marker: proposes switching between ETCS L2 and Hybrid L3. The
     * switch is never immediate - the message window shows the proposal (ADVISORY border) and
     * the confirm key is highlighted for 10 seconds; only pressing the confirm key within that
     * window performs the switch. Clicking the marker again cancels the proposal.
     */
    public void proposeEtcsLevel3Toggle() {
        if (train == null || !activeStmMode().isEtcs() || routeSettingsOpen || cbtcMenuOpen) return;
        if (level3ConfirmPending) {
            cancelLevel3Pending();
            return;
        }
        TrainSettings settings = currentTrainSettings();
        if (settings == null) return;
        boolean targetL3 = !settings.etcsLevel3;
        level3ConfirmPending = true;
        level3ConfirmTarget = targetL3;
        level3ConfirmDeadlineMs = System.currentTimeMillis() + LEVEL3_CONFIRM_WINDOW_MS;
        ETCSMessages.push("etcs_level", ETCSMessages.Severity.ADVISORY,
                Component.translatable(targetL3 ? "realism.etcs.msg.level3_propose"
                        : "realism.etcs.msg.level2_propose").getString(), LEVEL3_CONFIRM_WINDOW_MS);
    }

    /** True while a level switch proposal is waiting for the confirm key (confirm key highlight). */
    public boolean isLevel3ConfirmPending() {
        if (!level3ConfirmPending) return false;
        if (!activeStmMode().isEtcs() || System.currentTimeMillis() > level3ConfirmDeadlineMs) {
            cancelLevel3Pending();
            return false;
        }
        return true;
    }

    /** Abandons a pending level switch (timeout, second click, menu opened, leaving the cab). */
    public void cancelLevel3Pending() {
        if (!level3ConfirmPending) return;
        level3ConfirmPending = false;
        ETCSMessages.clear("etcs_level");
    }

    /**
     * Confirm key while a level switch is pending: applies the switch inside the 10 second
     * window. Engaging L3 also engages AFB if it was off (L3 cannot run without AFB).
     */
    public boolean confirmLevel3Pending() {
        if (!isLevel3ConfirmPending()) return false;
        boolean targetL3 = level3ConfirmTarget;
        level3ConfirmPending = false;
        ETCSMessages.clear("etcs_level");
        if (!activeStmMode().isEtcs()) return false;
        TrainSettings current = currentTrainSettings();
        if (current == null) return false;
        TrainSettings updated = current.copy();
        boolean afbWasOff = !updated.afbEnabled;
        updated.etcsLevel3 = targetL3;
        if (targetL3) updated.afbEnabled = true;
        saveTrainSettings(updated);
        String key = targetL3
                ? (afbWasOff ? "realism.etcs.msg.level3_on_afb" : "realism.etcs.msg.level3_on")
                : "realism.etcs.msg.level3_off";
        ETCSMessages.push("etcs_level", ETCSMessages.Severity.INFO,
                Component.translatable(key).getString(), 3000);
        return true;
    }

    /**
     * Highest speed (km/h) from which ATO can still stop before the stop target at
     * {@code distanceM}, braking with the deceleration Create's {@code approachTargetSpeed}
     * applies (one acceleration step per tick). Returns 0 at/inside the stand-off and a
     * non-binding value when the target distance is unknown.
     */
    private double atoReachableSpeedKmh(double distanceM) {
        if (Double.isNaN(distanceM)) return Double.MAX_VALUE;
        double reach = distanceM - ATO_STOP_BUFFER_M;
        if (reach <= 0.0) return 0.0;
        double deceleration = train.acceleration(); // blocks/tick^2
        if (!(deceleration > 0.0)) return Double.MAX_VALUE;
        // v = sqrt(2 a s) in blocks/tick; 1 block/tick = 72 km/h.
        double blocksPerTick = Math.sqrt(2.0 * deceleration * ATO_BRAKE_SAFETY * reach);
        return Double.isFinite(blocksPerTick) ? blocksPerTick * 72.0 : Double.MAX_VALUE;
    }

    // ------------------------------------------------------------------ AFB brake intervention

    /**
     * Whether AFB may intervene in the given mode. AFB is a global train function (the
     * setting is not cleared by system switches) and works in every control system:
     * ETCS/LZB/CBTC follow the continuous speed-distance curve with a normal braking step,
     * while TVM430 and ETCS Hybrid L3 use trigger-type maximum braking. While CBTC ATO is
     * driving there is nothing for AFB to supervise, so it stays out of the way.
     */
    private boolean isAfbEngaged(StmMode mode) {
        if (mode == null) return false;
        TrainSettings settings = currentTrainSettings();
        if (settings == null || !settings.afbEnabled) return false;
        return !(mode == StmMode.CBTC && settings.atoEnabled);
    }

    /**
     * AFB (automatic braking intervention), server tick. AFB never accelerates and never
     * looks at the train's head/tail direction: it acts on |speed| only, which keeps it
     * correct for multiple units whose driver switches ends.
     * <p>
     * ETCS / LZB / CBTC follow the continuous speed-distance curve: the braking target is
     * the lower of the yellow-diamond cruise speed, the supervised speed limit and the
     * speed from which Create's own braking can still stop before the stop target.
     * TVM430 and ETCS Hybrid L3 use trigger-type supervision: once the speed is above the
     * target, AFB applies maximum braking (twice the normal acceleration step) and only
     * stops once the speed is back at the target. TVM430 takes the target from its line
     * limit / ladder curve; L3 takes it from the ETCS displayed braking curve and the
     * cruise speed. Riding the displayed curve with max braking (instead of a conservative
     * Create-braking cap with a normal step) is what lets L3 use the tighter virtual-block
     * stop targets.
     * <p>
     * In every mode the target is floored at {@link #AFB_RELEASE_SPEED_KMH}: below that
     * speed AFB does not brake, so the driver can stop at a station or shunt past a red
     * signal. AFB only brakes; when the limit rises again the driver has to apply W to
     * move off.
     */
    private void applyAfb(StmMode activeMode) {
        if (train == null || !isAfbEngaged(activeMode)) {
            afbCapKmh = Double.NaN;
            afbMaxBrake = false;
            afbControlledThisTick = false;
            return;
        }
        boolean tvm = activeMode == StmMode.STM_FRANCE;
        boolean hybridL3 = isEtcsLevel3Active(activeMode);
        boolean maxBrakeMode = tvm || hybridL3;
        double rawCap;
        if (tvm) {
            double lineLimit = Tvm430.currentLineLimitKmh(cachedSpeedLimits);
            double maxDecel = train.acceleration() * 2f * 400;
            double allowed = Double.isNaN(distanceToSignal)
                    ? lineLimit : Tvm430.allowedSpeedKmh(distanceToSignal, maxDecel);
            rawCap = Math.min(lineLimit, allowed);
        } else if (hybridL3) {
            double limit = Math.max(0.0, speedLimit);
            double cruise = Math.max(0.0, ETCStools.cruiseSpeedKmh(train));
            rawCap = Math.min(cruise, limit);
        } else {
            double limit = Math.max(0.0, speedLimit);
            double reachable = atoReachableSpeedKmh(distanceToSignal);
            double cruise = Math.max(0.0, ETCStools.cruiseSpeedKmh(train));
            rawCap = Math.min(Math.min(cruise, limit), reachable);
        }
        if (Double.isNaN(rawCap)) rawCap = AFB_RELEASE_SPEED_KMH;
        double cap = Math.max(rawCap, AFB_RELEASE_SPEED_KMH);
        afbCapKmh = cap;
        afbMaxBrake = maxBrakeMode;

        double speedKmh = Math.abs(train.speed) * 72.0;
        boolean overCap = speedKmh > cap + AFB_TRIGGER_EPS_KMH;
        if (overCap && train.speed != 0.0 && (maxBrakeMode || !afbControlledThisTick)) {
            double dir = train.speed < 0.0 ? -1.0 : 1.0;
            train.targetSpeed = cap / 72.0 * dir;
            train.manualTick = true;
            // Trigger-type modes brake at maximum rate; the curve modes use the normal step.
            train.approachTargetSpeed(maxBrakeMode ? 2 : 1);
        }
        afbControlledThisTick = false;
    }

    /**
     * Clamps the manual target speed computed by Create's control handler just before it is
     * applied. Without this, holding W and AFB braking would cancel out. For the curve modes
     * the manual target is limited to the braking target and Create applies the brake step
     * itself. In the trigger-type modes (TVM430, Hybrid L3) the control step is neutralised
     * only while the train is already over the target, so that applyAfb can brake at the full
     * rate in the train tick; below the target the driver can still accelerate normally up to
     * it (and never past it).
     */
    public void clampAfbManualTarget(Train target) {
        if (target == null) return;
        TrainSettings settings = currentTrainSettingsFor(target);
        if (settings == null || !settings.afbEnabled || !toUpdate) return;
        StmMode mode = settings.stmMode;
        if (mode == StmMode.CBTC && settings.atoEnabled) return;
        double cap = afbCapKmh;
        if (Double.isNaN(cap)) return;
        double blocks = cap / 72.0;
        if (afbMaxBrake && Math.abs(target.speed) * 72.0 > cap + AFB_TRIGGER_EPS_KMH) {
            // Already over the target: neutralise the manual step and let applyAfb perform
            // the full-rate braking in the train tick instead.
            target.targetSpeed = target.speed;
            return;
        }
        if (target.targetSpeed > blocks) target.targetSpeed = blocks;
        else if (target.targetSpeed < -blocks) target.targetSpeed = -blocks;
        afbControlledThisTick = true;
    }

    /** Server-side ATO dropout: clears the flag on the train, syncs clients and posts the reason. */
    private void disengageCbtcAto(String reasonKey) {
        TrainSettings current = currentTrainSettings();
        if (current == null || !current.atoEnabled) return;
        TrainSettings updated = current.copy();
        updated.atoEnabled = false;
        if (train instanceof ITrainInterface rtrain) {
            TrainSettings committed = updated.copy();
            rtrain.realism$setSettings(committed);
            RNetworking.sendToAll(new TrainSettingsUpdatePacket(committed, train.id));
        }
        ETCSMessages.push("ato", ETCSMessages.Severity.WARNING,
                Component.translatable(reasonKey).getString(), 3000);
    }

    /** True while CBTC uses moving block; false means quasi-moving block (fixed block boundaries). */
    public boolean isCbtcMovingBlockEnabled() {
        TrainSettings settings = currentTrainSettings();
        return settings != null && settings.cbtcMovingBlock;
    }

    /** True when the ahead track schematic strip under the CBTC DMI is enabled (default off). */
    public boolean isCbtcShowSchematicEnabled() {
        TrainSettings settings = currentTrainSettings();
        return settings != null && settings.cbtcShowSchematic;
    }

    // ------------------------------------------------------------------ CBTC settings menu

    public boolean isCbtcMenuOpen() {
        return cbtcMenuOpen;
    }

    /** Opens or closes CBTC's own settings menu (MENU key on the CBTC screen). */
    public void toggleCbtcMenu() {
        if (cbtcMenuOpen) {
            closeCbtcMenu();
            return;
        }
        cancelLevel3Pending();
        // The CBTC menu and the ETCS settings pages are mutually exclusive.
        routeSettingsOpen = false;
        routeSettingsPage = 0;
        trainSettingsEditing = false;
        trainSettingsDraft = null;
        cbtcMenuOpen = true;
        cbtcMenuIndex = 0;
        cbtcMarginEditing = false;
    }

    public void closeCbtcMenu() {
        cbtcMenuOpen = false;
        cbtcMenuIndex = 0;
        cbtcMarginEditing = false;
    }

    /** UP/DOWN: move the selection; while editing the margin they decrease / increase it by 1 m. */
    public void cbtcMenuMove(int delta) {
        if (!cbtcMenuOpen) return;
        if (cbtcMarginEditing) {
            double minimum = MovingBlock.minimumMargin(train);
            cbtcMarginDraft = clamp(cbtcMarginDraft + delta, minimum, MovingBlock.MAX_MARGIN_M);
            cbtcMarginTouched = true;
            return;
        }
        cbtcMenuIndex = Math.floorMod(cbtcMenuIndex + delta, CBTC_MENU_ROWS);
    }

    /** OK: toggle the block system, edit the margin, confirm the margin edit, or close on Back. */
    public void cbtcMenuAccept() {
        if (!cbtcMenuOpen) return;
        if (cbtcMarginEditing) {
            commitCbtcMarginEdit();
            return;
        }
        switch (cbtcMenuIndex) {
            case 0 -> {
                TrainSettings current = currentTrainSettings();
                if (current == null) return;
                TrainSettings updated = current.copy();
                updated.cbtcMovingBlock = !updated.cbtcMovingBlock;
                saveTrainSettings(updated);
            }
            case 1 -> {
                TrainSettings current = currentTrainSettings();
                cbtcMarginEditFromAuto = current == null || current.cbtcMarginM <= 0;
                cbtcMarginDraft = cbtcMarginEditFromAuto
                        ? Math.round(MovingBlock.autoMargin(train))
                        : Math.max(Math.round(current.cbtcMarginM), Math.round(MovingBlock.minimumMargin(train)));
                cbtcMarginTouched = false;
                cbtcMarginEditing = true;
            }
            case 2 -> {
                TrainSettings current = currentTrainSettings();
                if (current == null) return;
                TrainSettings updated = current.copy();
                updated.cbtcShowSchematic = !updated.cbtcShowSchematic;
                saveTrainSettings(updated);
            }
            default -> closeCbtcMenu();
        }
    }

    /** Commits a margin edit: zero means automatic (2 carriage lengths), never below that minimum. */
    private void commitCbtcMarginEdit() {
        if (!cbtcMarginEditing) return;
        cbtcMarginEditing = false;
        TrainSettings current = currentTrainSettings();
        if (current == null) return;
        TrainSettings updated = current.copy();
        double minimum = MovingBlock.minimumMargin(train);
        updated.cbtcMarginM = (cbtcMarginEditFromAuto && !cbtcMarginTouched)
                ? 0.0
                : clamp(cbtcMarginDraft, minimum, MovingBlock.MAX_MARGIN_M);
        saveTrainSettings(updated);
    }

    /** Mouse click inside the CBTC menu (DMI units). Returns true when the click was consumed. */
    public boolean cbtcMenuClick(double dmiX, double dmiY) {
        if (!cbtcMenuOpen) return false;
        int row = Cbtc.menuRowAt(dmiX, dmiY);
        if (row < 0) return Cbtc.menuPanelHit(dmiX, dmiY);
        if (cbtcMarginEditing) {
            commitCbtcMarginEdit();
            cbtcMenuIndex = row;
            return true;
        }
        cbtcMenuIndex = row;
        cbtcMenuAccept();
        return true;
    }

    /** True while CBTC ATO automatic train operation is engaged. */
    public boolean isCbtcAtoEnabled() {
        TrainSettings settings = currentTrainSettings();
        return settings != null && settings.atoEnabled;
    }

    /** Toggles CBTC ATO from the CBTC bottom bar (optimistic local update + save packet). */
    public void toggleCbtcAto() {
        TrainSettings current = currentTrainSettings();
        if (current == null) return;
        TrainSettings updated = current.copy();
        if (!updated.atoEnabled) {
            // ATO cannot run without a destination to route and stop at.
            RouteGuidance guidance = currentGuidance();
            if (guidance == null || !guidance.hasDestination() || cachedDestBehind) {
                ETCSMessages.push("ato", ETCSMessages.Severity.WARNING,
                        Component.translatable("realism.etcs.msg.ato_no_dest").getString(), 3000);
                return;
            }
        }
        updated.atoEnabled = !updated.atoEnabled;
        saveTrainSettings(updated);
        ETCSMessages.push("ato", ETCSMessages.Severity.INFO,
                Component.translatable(updated.atoEnabled ? "realism.etcs.msg.ato_on"
                        : "realism.etcs.msg.ato_off").getString(), 3000);
    }

    private static RouteGuidance currentGuidance() {
        Minecraft mc = Minecraft.getInstance();
        return mc.player == null ? null : RouteGuidanceManager.getClient(mc.player.getUUID());
    }

    /** Optimistic client update + save packet, shared by the settings page and any future UI. */
    private static void applyRouteDestination(String destinationName) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        UUID playerId = mc.player.getUUID();
        RouteGuidance before = RouteGuidanceManager.getClient(playerId);
        boolean hadDestination = before.hasDestination();
        // Capture before setClient: it mutates the shared RouteGuidance instance in place.
        String previousDestination = before.destinationName;
        String destination = destinationName == null ? "" : destinationName.trim();

        RouteGuidanceManager.setClient(playerId, destination);
        RouteGuidanceManager.markClientPending(playerId);

        if (!destination.isEmpty()) {
            if (!hadDestination) {
                ETCSMessages.push("route", ETCSMessages.Severity.INFO,
                        Component.translatable("realism.etcs.msg.route_found", destination).getString(), 4000);
            } else if (!destination.equals(previousDestination)) {
                ETCSMessages.push("route", ETCSMessages.Severity.INFO,
                        Component.translatable("realism.etcs.msg.route_changed", destination).getString(), 4000);
            }
        } else if (hadDestination) {
            ETCSMessages.push("route", ETCSMessages.Severity.INFO,
                    Component.translatable("realism.etcs.msg.guidance_cleared").getString(), 3000);
        }
        RNetworking.sendToServer(new RouteGuidanceSavePacket(destination));
    }

    /** Every station name known to the client, sorted case-insensitively. */
    private static List<String> availableStations() {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        try {
            for (TrackGraph graph : Create.RAILWAYS.sided(null).trackNetworks.values()) {
                for (GlobalStation station : graph.getPoints(EdgePointType.STATION)) {
                    if (station.name != null && !station.name.isBlank()) names.add(station.name);
                }
            }
        } catch (Throwable ignored) {
            // The client-side graph may not be synced yet; show an empty list instead.
        }
        List<String> sorted = new ArrayList<>(names);
        sorted.sort((a, b) -> a.toLowerCase(Locale.ROOT).compareTo(b.toLowerCase(Locale.ROOT)));
        return sorted;
    }

    /**
     * Settings pages drawn over the whole right-hand glass area of the DMI (texture x279-491,
     * y14-353), replacing both the route overview and the target panel. Rows can be clicked
     * directly; the bezel keys remain the secondary control (up/down move the selection,
     * ENTER accepts, MAIN returns).
     */
    private void renderRouteSettings(GuiGraphics graphics, int xPos, int yPos) {
        final int x0 = xPos + SETTINGS_X;
        final int y0 = yPos + SETTINGS_Y;
        final int w = SETTINGS_W;
        final int h = SETTINGS_H;
        final int amber = 0xFFFFB300;
        final int grey = 0xFF9AA0AA;

        // Cover the whole right screen so no live route/scale art shows through the menu.
        graphics.fill(x0, y0, x0 + w, y0 + h, 0xFF070B12);
        graphics.fill(x0, y0, x0 + w, y0 + 1, 0xFF3A4252);
        graphics.fill(x0, y0 + h - 1, x0 + w, y0 + h, 0xFF3A4252);
        graphics.fill(x0, y0, x0 + 1, y0 + h, 0xFF3A4252);
        graphics.fill(x0 + w - 1, y0, x0 + w, y0 + h, 0xFF3A4252);

        Font font = Minecraft.getInstance().font;
        String title = Component.translatable(switch (routeSettingsPage) {
            case 0 -> "realism.etcs.route_settings.title";
            case 1 -> "realism.etcs.route_settings.select_station";
            case STM_PAGE -> "realism.etcs.stm_settings.title";
            default -> "realism.etcs.train_settings.title";
        }).getString();
        graphics.drawString(font, fitText(font, title, w - 36), x0 + 7, y0 + 6, amber, false);
        graphics.fill(x0 + 5, y0 + 18, x0 + w - 5, y0 + 19, 0xFF39414F);

        switch (routeSettingsPage) {
            case 0 -> renderRouteSettingsMenu(graphics, font, x0, y0, w, amber, grey);
            case 1 -> renderRouteStationList(graphics, font, x0, y0, w, h, amber, grey);
            case STM_PAGE -> renderStmSettings(graphics, font, x0, y0, w, amber, grey);
            default -> renderTrainSettings(graphics, font, x0, y0, w, amber, grey);
        }

        String hint = Component.translatable(switch (routeSettingsPage) {
            case 0 -> "realism.etcs.route_settings.hint_menu";
            case 1 -> "realism.etcs.route_settings.hint_list";
            case STM_PAGE -> "realism.etcs.stm_settings.hint";
            default -> trainSettingsEditing
                    ? "realism.etcs.train_settings.edit_hint"
                    : "realism.etcs.train_settings.hint";
        }).getString();
        graphics.drawString(font, fitText(font, hint, w - 14), x0 + 7, y0 + h - 13, 0xFF6E7787, false);
    }

    /**
     * Mouse click on the DMI glass, in DMI texture units. Only the settings pages react;
     * clicking a row selects it and performs the same action as ENTER on that row, so the
     * bezel keys and the mouse are interchangeable. Returns true when the click was consumed.
     */
    public boolean routeSettingsClick(double dmiX, double dmiY) {
        if (!routeSettingsOpen) return false;
        if (dmiX < SETTINGS_X || dmiX >= SETTINGS_X + SETTINGS_W
                || dmiY < SETTINGS_Y || dmiY >= SETTINGS_Y + SETTINGS_H) {
            return false;
        }
        return switch (routeSettingsPage) {
            case 0 -> clickRouteMenuRow(dmiY);
            case 1 -> clickStationRow(dmiY);
            case STM_PAGE -> clickStmRow(dmiY);
            default -> clickTrainSettingRow(dmiY);
        };
    }

    private boolean clickStmRow(double dmiY) {
        int row = rowAt(dmiY, STM_MENU_TOP, STM_MENU_ROW_H, StmMode.values().length);
        if (row < 0) return false;
        routeSettingsIndex = row;
        stmSettingsAccept();
        return true;
    }

    private boolean clickRouteMenuRow(double dmiY) {
        int row = rowAt(dmiY, ROUTE_MENU_TOP, ROUTE_MENU_ROW_H, ROUTE_MENU_ITEMS);
        if (row < 0) return false;
        routeSettingsIndex = row;
        routeSettingsAccept();
        return true;
    }

    private boolean clickStationRow(double dmiY) {
        int row = rowAt(dmiY, STATION_LIST_TOP, STATION_ROW_H, ROUTE_SETTINGS_ROWS);
        if (row < 0) return false;
        int index = routeSettingsScroll + row;
        if (index < 0 || index >= routeSettingsFiltered.size()) return false;
        routeSettingsIndex = index;
        applyRouteDestination(routeSettingsFiltered.get(index));
        closeRouteSettings();
        return true;
    }

    private boolean clickTrainSettingRow(double dmiY) {
        List<Integer> rows = trainSettingRows();
        int row = rowAt(dmiY, TRAIN_SETTINGS_TOP, TRAIN_SETTINGS_ROW_H, rows.size());
        if (row < 0) return false;
        if (trainSettingsEditing) {
            // Clicking the row being edited confirms it; clicking another row commits the
            // edit and moves the selection there.
            trainSettingsAccept();
            routeSettingsIndex = row;
            return true;
        }
        routeSettingsIndex = row;
        trainSettingsAccept();
        return true;
    }

    /** Row index under a click, with a small padding matching the drawn row highlight. */
    private static int rowAt(double dmiY, int top, int rowHeight, int count) {
        if (count <= 0) return -1;
        int row = (int) Math.floor((dmiY - top + 4) / rowHeight);
        return row >= 0 && row < count ? row : -1;
    }

    private void renderRouteSettingsMenu(GuiGraphics graphics, Font font, int x0, int y0, int w,
                                         int amber, int grey) {
        String[] labels = {
                Component.translatable("realism.etcs.route_settings.set_destination").getString(),
                Component.translatable("realism.etcs.route_settings.clear").getString(),
                Component.translatable("realism.etcs.route_settings.back").getString()
        };
        int rowY = y0 + (ROUTE_MENU_TOP - SETTINGS_Y);
        for (int i = 0; i < labels.length; i++) {
            drawRouteSettingsRow(graphics, font, x0, w, rowY + i * ROUTE_MENU_ROW_H, labels[i],
                    i == routeSettingsIndex, false, amber);
        }

        RouteGuidance guidance = currentGuidance();
        String current = guidance != null && guidance.hasDestination()
                ? guidance.destinationName
                : Component.translatable("realism.etcs.route_settings.none").getString();
        int infoY = rowY + labels.length * ROUTE_MENU_ROW_H + 18;
        graphics.drawString(font, Component.translatable("realism.etcs.route_settings.current").getString(),
                x0 + 8, infoY, grey, false);
        graphics.drawString(font, fitText(font, current, w - 16), x0 + 8, infoY + 13, 0xFFD6D9DF, false);
    }

    private void renderRouteStationList(GuiGraphics graphics, Font font, int x0, int y0, int w, int h,
                                        int amber, int grey) {
        // Visible search bar: typing filters the station list live.
        int barX = x0 + (searchBarDmiX() - SETTINGS_X);
        int barY = y0 + (searchBarDmiY() - SETTINGS_Y);
        int barW = searchBarDmiWidth();
        int barH = searchBarDmiHeight();
        graphics.fill(barX, barY, barX + barW, barY + barH, 0xFF101720);
        graphics.fill(barX, barY, barX + barW, barY + 1, 0xFF39414F);
        graphics.fill(barX, barY + barH - 1, barX + barW, barY + barH, 0xFF39414F);
        graphics.fill(barX, barY, barX + 1, barY + barH, 0xFF39414F);
        graphics.fill(barX + barW - 1, barY, barX + barW, barY + barH, 0xFF39414F);

        boolean empty = routeSettingsQuery.isEmpty();
        String shown = empty
                ? Component.translatable("realism.etcs.route_settings.search_hint").getString()
                : routeSettingsQuery;
        String fitted = fitText(font, shown, barW - 12);
        graphics.drawString(font, fitted, barX + 6, barY + 6, empty ? 0xFF6E7787 : 0xFFD6D9DF, false);
        if ((System.currentTimeMillis() / 500) % 2 == 0) {
            int caretX = Math.min(barX + barW - 4, barX + 6 + font.width(fitted));
            graphics.fill(caretX, barY + 5, caretX + 1, barY + barH - 5, amber);
        }

        int size = routeSettingsFiltered.size();
        if (size == 0) {
            String message = routeSettingsStations.isEmpty()
                    ? Component.translatable("realism.etcs.route_settings.no_stations").getString()
                    : Component.translatable("realism.etcs.route_settings.no_matches").getString();
            graphics.drawString(font, message, x0 + 8, y0 + 62, grey, false);
            return;
        }

        RouteGuidance guidance = currentGuidance();
        String currentName = guidance != null && guidance.hasDestination() ? guidance.destinationName : null;
        int listTop = y0 + (STATION_LIST_TOP - SETTINGS_Y);
        int rowHeight = STATION_ROW_H;
        for (int row = 0; row < ROUTE_SETTINGS_ROWS; row++) {
            int index = routeSettingsScroll + row;
            if (index >= size) break;
            String name = routeSettingsFiltered.get(index);
            drawRouteSettingsRow(graphics, font, x0, w, listTop + row * rowHeight, name,
                    index == routeSettingsIndex, name.equals(currentName), amber);
        }

        String position = (routeSettingsIndex + 1) + "/" + size;
        graphics.drawString(font, position, x0 + w - 8 - font.width(position), y0 + 7, grey, false);
    }

    /** STM / train control system switch page, showing the active mode and reserved ones. */
    private void renderStmSettings(GuiGraphics graphics, Font font, int x0, int y0, int w,
                                   int amber, int grey) {
        StmMode active = activeStmMode();
        StmMode[] modes = StmMode.values();
        int rowY = y0 + (STM_MENU_TOP - SETTINGS_Y);
        for (int i = 0; i < modes.length; i++) {
            StmMode mode = modes[i];
            String label = Component.translatable(mode.translationKey()).getString();
            String status = mode == active
                    ? Component.translatable("realism.etcs.stm_settings.active").getString()
                    : (mode.isSelectable() ? ""
                    : Component.translatable("realism.etcs.stm_settings.unavailable").getString());
            drawTrainSettingsRow(graphics, font, x0, w, rowY + i * STM_MENU_ROW_H,
                    label, status, i == routeSettingsIndex, false, amber);
        }
    }

    private void renderTrainSettings(GuiGraphics graphics, Font font, int x0, int y0, int w,
                                     int amber, int grey) {
        if (trainSettingsDraft == null) return;
        List<Integer> rows = trainSettingRows();
        int rowY = y0 + (TRAIN_SETTINGS_TOP - SETTINGS_Y);
        int rowHeight = TRAIN_SETTINGS_ROW_H;
        for (int i = 0; i < rows.size(); i++) {
            int id = rows.get(i);
            boolean selected = i == routeSettingsIndex;
            boolean editing = selected && trainSettingsEditing && isNumericTrainSetting(id);
            drawTrainSettingsRow(graphics, font, x0, w, rowY + i * rowHeight,
                    trainSettingLabel(id), trainSettingValue(id), selected, editing, amber);
        }
    }

    private void drawTrainSettingsRow(GuiGraphics graphics, Font font, int x0, int w, int y,
                                      String label, String value, boolean selected, boolean editing, int amber) {
        if (selected) {
            graphics.fill(x0 + 4, y - 3, x0 + w - 5, y + 11, 0x33FFB300);
            graphics.fill(x0 + 4, y - 3, x0 + 5, y + 11, amber);
        }
        String displayValue = editing ? "< " + value + " >" : value;
        int valueWidth = Math.min(font.width(displayValue), (w - 24) / 2);
        String fittedLabel = fitText(font, label, w - 24 - valueWidth);
        graphics.drawString(font, fittedLabel, x0 + 8, y, selected ? 0xFFFFD066 : 0xFFD6D9DF, false);
        graphics.drawString(font, fitText(font, displayValue, valueWidth + 8),
                x0 + w - 8 - font.width(fitText(font, displayValue, valueWidth + 8)), y,
                editing ? 0xFFFFB300 : (selected ? 0xFFFFD066 : greyColor()), false);
    }

    private static int greyColor() {
        return 0xFFD6D9DF;
    }

    private static boolean isNumericTrainSetting(int id) {
        return id == TS_MIN_SPEED || id == TS_MAX_TILT || id == TS_TILT_INTENSITY || id == TS_ACCEL_VALUE;
    }

    private String trainSettingLabel(int id) {
        return Component.translatable(switch (id) {
            case TS_TILT_MODE -> "realism.gui.tilt.label";
            case TS_TILT_DIRECTION -> "realism.gui.tilt.direction.label";
            case TS_MIN_SPEED -> "realism.gui.tilt.min_speed.label";
            case TS_MAX_TILT -> "realism.gui.tilt.max_tilt.label";
            case TS_TILT_INTENSITY -> "realism.gui.tilt.intensity.label";
            case TS_ACCEL_MODE -> "realism.gui.accel.label";
            case TS_ACCEL_VALUE -> "realism.gui.accel.value.label";
            case TS_AFB -> "realism.gui.afb.label";
            default -> "realism.etcs.train_settings.title";
        }).getString();
    }

    private String trainSettingValue(int id) {
        TrainSettings s = trainSettingsDraft;
        if (s == null) return "";
        return switch (id) {
            case TS_TILT_MODE -> Component.translatable("realism.gui.tilt." +
                    s.ts.name().toLowerCase(Locale.ROOT)).getString();
            case TS_TILT_DIRECTION -> Component.translatable(s.Inside
                    ? "realism.gui.tilt.direction.inside"
                    : "realism.gui.tilt.direction.outside").getString();
            case TS_MIN_SPEED -> String.format(Locale.ROOT, "%.0f", s.customMinSpeed);
            case TS_MAX_TILT -> String.format(Locale.ROOT, "%.1f°", s.customMaxTilt);
            case TS_TILT_INTENSITY -> String.format(Locale.ROOT, "%.1f", s.customTiltIntensity);
            case TS_ACCEL_MODE -> Component.translatable(switch (s.as) {
                case NONE -> "realism.gui.accel.setting.none";
                case REALISTIC -> "realism.gui.accel.setting.standard";
                case CUSTOM -> "realism.gui.accel.setting.custom";
            }).getString();
            case TS_ACCEL_VALUE -> String.format(Locale.ROOT, "%.1f m/s^2", s.customAcceleration);
            case TS_AFB -> Component.translatable(s.afbEnabled
                    ? "realism.gui.afb.on" : "realism.gui.afb.off").getString();
            default -> "";
        };
    }

    private void drawRouteSettingsRow(GuiGraphics graphics, Font font, int x0, int w, int y,
                                      String text, boolean selected, boolean current, int amber) {
        if (selected) {
            graphics.fill(x0 + 4, y - 2, x0 + w - 5, y + 9, 0x33FFB300);
            graphics.fill(x0 + 4, y - 2, x0 + 5, y + 9, amber);
        }
        String label = (current ? "* " : "") + text;
        graphics.drawString(font, fitText(font, label, w - 20), x0 + 8, y,
                selected ? 0xFFFFD066 : 0xFFD6D9DF, false);
    }

    /** Truncates text with an ellipsis so it never leaves its cell. */
    private static String fitText(Font font, String text, int maxWidth) {
        if (font.width(text) <= maxWidth) return text;
        String ellipsis = "...";
        String trimmed = text;
        while (trimmed.length() > 1 && font.width(trimmed + ellipsis) > maxWidth) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed + ellipsis;
    }

    public void renderETCSlimits(GuiGraphics graphics, PoseStack posestack, int Xpos, int Ypos) {
        posestack.pushPose();
        posestack.translate(Xpos + 361, Ypos + 227, 0);
        int CurrentY = 0;

        ResourceLocation startTex = new ResourceLocation("realism:textures/etcsplusstart.png");
        ResourceLocation midTex = new ResourceLocation("realism:textures/etcsplusmid.png");
        ResourceLocation endTex = new ResourceLocation("realism:textures/etcsplusend.png");
        ResourceLocation flagTex = new ResourceLocation("realism:textures/flag.png");

        // Scale boundaries based on zoom to match calculateDistancePixelPosition
        double scaledMax = 4000.0 / zoom;
        double scaledBoundary1 = 1.0 / zoom;
        double scaledBoundary2 = 100.0 / zoom;
        double scaledBoundary3 = 200.0 / zoom;
        double scaledBoundary4 = 300.0 / zoom;
        double scaledBoundary5 = 400.0 / zoom;
        double scaledBoundary6 = 500.0 / zoom;
        double scaledBoundary7 = 1000.0 / zoom;
        double scaledBoundary8 = 2000.0 / zoom;

        // Handle case where distance is beyond max range
        if (distanceToSignal > scaledMax) {
            CurrentY -= 9;
            renderElement(graphics, startTex, 0, CurrentY, 15, 9);

            for (int i = 0; i < 198; i++) {
                CurrentY -= 1;
                renderElement(graphics, midTex, 0, CurrentY, 15, 1);
            }

            posestack.popPose();
            return;
        }
        // Start rendering

        if(distanceToSignal >100) {
            CurrentY -= 9;
            renderElement(graphics, startTex, 0, CurrentY, 15, 9);
        }

        // 1st range: 0-1/zoom units
        double range1 = Math.min(scaledBoundary1, distanceToSignal);
        int pixelLength1 = (int)(range1 * 0.25 * zoom);

        // Render first segment
        for (int i = 0; i < pixelLength1; i++) {
            CurrentY -= 1;
            renderElement(graphics, midTex, 0, CurrentY, 15, 1);
        }

        // Exit if within the first boundary
        if (distanceToSignal <= scaledBoundary1) {
            CurrentY -= 9;
            renderElement(graphics, endTex, 0, CurrentY, 15, 9);
            renderElement(graphics, flagTex, 15, CurrentY, 19, 11);
            posestack.popPose();
            return;
        }

        // 2nd range: 1-100/zoom units
        double range2 = Math.min(scaledBoundary2, distanceToSignal) - scaledBoundary1;
        int pixelLength2 = (int)(range2 * 0.36 * zoom);

        // Render second segment
        for (int i = 0; i < pixelLength2; i++) {
            CurrentY -= 1;
            renderElement(graphics, midTex, 0, CurrentY, 15, 1);
        }

        // Exit if within second boundary
        if (distanceToSignal <= scaledBoundary2) {
            CurrentY -= 9;
            renderElement(graphics, endTex, 0, CurrentY, 15, 9);
            renderElement(graphics, flagTex, 15, CurrentY, 19, 11);
            posestack.popPose();
            return;
        }

        // 3rd range: 100-200/zoom units
        double range3 = Math.min(scaledBoundary3, distanceToSignal) - scaledBoundary2;
        int pixelLength3 = (int)(range3 * 0.21 * zoom);

        // Render third segment
        for (int i = 0; i < pixelLength3; i++) {
            CurrentY -= 1;
            renderElement(graphics, midTex, 0, CurrentY, 15, 1);
        }

        // Exit if within third boundary
        if (distanceToSignal <= scaledBoundary3) {
            CurrentY -= 9;
            renderElement(graphics, endTex, 0, CurrentY, 15, 9);
            renderElement(graphics, flagTex, 15, CurrentY, 19, 11);
            posestack.popPose();
            return;
        }

        // 4th range: 200-300/zoom units
        double range4 = Math.min(scaledBoundary4, distanceToSignal) - scaledBoundary3;
        int pixelLength4 = (int)(range4 * 0.14 * zoom);

        // Render fourth segment
        for (int i = 0; i < pixelLength4; i++) {
            CurrentY -= 1;
            renderElement(graphics, midTex, 0, CurrentY, 15, 1);
        }

        // Exit if within fourth boundary
        if (distanceToSignal <= scaledBoundary4) {
            CurrentY -= 9;
            renderElement(graphics, endTex, 0, CurrentY, 15, 9);
            renderElement(graphics, flagTex, 15, CurrentY, 19, 11);
            posestack.popPose();
            return;
        }

        // 5th range: 300-400/zoom units
        double range5 = Math.min(scaledBoundary5, distanceToSignal) - scaledBoundary4;
        int pixelLength5 = (int)(range5 * 0.11 * zoom);

        // Render fifth segment
        for (int i = 0; i < pixelLength5; i++) {
            CurrentY -= 1;
            renderElement(graphics, midTex, 0, CurrentY, 15, 1);
        }

        // Exit if within fifth boundary
        if (distanceToSignal <= scaledBoundary5) {
            CurrentY -= 9;
            renderElement(graphics, endTex, 0, CurrentY, 15, 9);
            renderElement(graphics, flagTex, 15, CurrentY, 19, 11);
            posestack.popPose();
            return;
        }

        // 6th range: 400-500/zoom units
        double range6 = Math.min(scaledBoundary6, distanceToSignal) - scaledBoundary5;
        int pixelLength6 = (int)(range6 * 0.11 * zoom);

        // Render sixth segment
        for (int i = 0; i < pixelLength6; i++) {
            CurrentY -= 1;
            renderElement(graphics, midTex, 0, CurrentY, 15, 1);
        }

        // Exit if within sixth boundary
        if (distanceToSignal <= scaledBoundary6) {
            CurrentY -= 9;
            renderElement(graphics, endTex, 0, CurrentY, 15, 9);
            renderElement(graphics, flagTex, 15, CurrentY, 19, 11);
            posestack.popPose();
            return;
        }

        // 7th range: 500-1000/zoom units
        double range7 = Math.min(scaledBoundary7, distanceToSignal) - scaledBoundary6;
        int pixelLength7 = (int)(range7 * 0.068 * zoom);

        // Render seventh segment
        for (int i = 0; i < pixelLength7; i++) {
            CurrentY -= 1;
            renderElement(graphics, midTex, 0, CurrentY, 15, 1);
        }

        // Exit if within seventh boundary
        if (distanceToSignal <= scaledBoundary7) {
            CurrentY -= 9;
            renderElement(graphics, endTex, 0, CurrentY, 15, 9);
            renderElement(graphics, flagTex, 15, CurrentY, 19, 11);
            posestack.popPose();
            return;
        }

        // 8th range: 1000-2000/zoom units
        double range8 = Math.min(scaledBoundary8, distanceToSignal) - scaledBoundary7;
        int pixelLength8 = (int)(range8 * 0.034 * zoom);

        // Render eighth segment
        for (int i = 0; i < pixelLength8; i++) {
            CurrentY -= 1;
            renderElement(graphics, midTex, 0, CurrentY, 15, 1);
        }

        // Exit if within eighth boundary
        if (distanceToSignal <= scaledBoundary8) {
            CurrentY -= 9;
            renderElement(graphics, endTex, 0, CurrentY, 15, 9);
            renderElement(graphics, flagTex, 15, CurrentY, 19, 11);
            posestack.popPose();
            return;
        }

        // 9th range: 2000+ units
        double range9 = distanceToSignal - scaledBoundary8;
        int pixelLength9 = (int)(range9 * 0.017 * zoom);

        // Render ninth segment
        for (int i = 0; i < pixelLength9; i++) {
            CurrentY -= 1;
            renderElement(graphics, midTex, 0, CurrentY, 15, 1);
        }

        // End rendering
        CurrentY -= 9;
        renderElement(graphics, endTex, 0, CurrentY, 15, 9);
        renderElement(graphics, flagTex, 15, CurrentY, 19, 11);
        posestack.popPose();
    }

    public void renderBrakingCurve(GuiGraphics graphics, PoseStack poseStack, int xPos, int yPos) {
        float currentSpeed = (float) Math.abs(train.speed * 20f * 3.6f);
        float distance = (float) distanceToSignal;

        // Recalculate these values client-side
        double allowedSpeed = speedLimit;

        boolean approachingBrakingZone = distance <= (cachedWarningBrakingDist * 1.5) + 100;

        // Determine curve color
        int curveColor;
        if (currentSpeed > speedLimit) {
            curveColor = 0xFFFF0000;  // Red
            startWarningLoop();
        } else if (cachedCurveIsDropping || approachingBrakingZone) {
            curveColor = 0xFFFFFF00;  // Yellow
            stopWarningLoop();

        } else {
            curveColor = 0xFF888888;  // Gray
            //braking = false;
            stopWarningLoop();
        }

        // Optimize render speed curve using calculated values
        optimizedRenderSpeedCurve(graphics, poseStack, xPos + 155, yPos + 119, allowedSpeed, curveColor);
    }

    public void renderOverviewItems(GuiGraphics graphics, int xPos, int yPos, int zoom) {
        Font font = Minecraft.getInstance().font;
        ResourceLocation flag = new ResourceLocation("realism:textures/flag.png");
        for (SpeedLimit s : cachedSpeedLimits){
            if (s.distance() > distanceToSignal){continue;}
            int pixelPos = calculateDistancePixelPosition(s.distance(), zoom);
            //int pixelPos = 1;
            // Render the item at the calculated position
            renderElement(graphics, flag, xPos+386 , yPos +235 - pixelPos, 19, 11);
            graphics.drawString(font, String.valueOf((int)s.speedLimit()), xPos+406, yPos+235 - pixelPos, 0xFFFFFFFF);
        }
        if( distanceToBrakingPoint >0 && distanceToBrakingPoint < ((double) 4000 /zoom)){
            int pixelPos = calculateDistancePixelPosition(distanceToBrakingPoint, zoom);
            //int pixelPos = 1;
            // Render the item at the calculated position
            graphics.fill(xPos+396, yPos+235-pixelPos, xPos+471, yPos+238-pixelPos, 0xFFFFFF00);
        }







    }


    public int calculateDistancePixelPosition(double distance, int zoom) {
        int pixelPos = 0;

        // Scale distance boundaries by zoom factor
        double scaledMax = 4000.0 / zoom;
        double scaledBoundary1 = 100.0 / zoom;
        double scaledBoundary2 = 200.0 / zoom;
        double scaledBoundary3 = 300.0 / zoom;
        double scaledBoundary4 = 400.0 / zoom;
        double scaledBoundary5 = 500.0 / zoom;
        double scaledBoundary6 = 1000.0 / zoom;
        double scaledBoundary7 = 2000.0 / zoom;
        double scaledBoundary8 = 4000.0 / zoom;

        if (distance > scaledMax) {
            return 198; // Maximum offset
        }
        // 1st range: 0-100/zoom units
        double range1 = Math.min(scaledBoundary1, distance);
        pixelPos += (int)(range1 * 0.25 * zoom);
        if (distance <= scaledBoundary1) {
            return pixelPos;
        }
        // 2nd range: 101-200/zoom units
        double range2 = Math.min(scaledBoundary2, distance) - scaledBoundary1;
        pixelPos += (int)(range2 * 0.36 * zoom);
        if (distance <= scaledBoundary2) {
            return pixelPos;
        }
        // 3rd range: 201-300/zoom units
        double range3 = Math.min(scaledBoundary3, distance) - scaledBoundary2;
        pixelPos += (int)(range3 * 0.21 * zoom);

        if (distance <= scaledBoundary3) {
            return pixelPos;
        }
        // 4th range: 301-400/zoom units
        double range4 = Math.min(scaledBoundary4, distance) - scaledBoundary3;
        pixelPos += (int)(range4 * 0.14 * zoom);

        if (distance <= scaledBoundary4) {
            return pixelPos;
        }

        // 5th range: 400-500/zoom units
        double range5 = Math.min(scaledBoundary5, distance) - scaledBoundary4;
        pixelPos += (int)(range5 * 0.11 * zoom);

        if (distance <= scaledBoundary5) {
            return pixelPos;
        }

        // 6th range: 501-1000/zoom units
        double range6 = Math.min(scaledBoundary6, distance) - scaledBoundary5;
        pixelPos += (int)(range6 * 0.068 * zoom);

        if (distance <= scaledBoundary6) {
            return pixelPos;
        }

        // 7th range: 1001-2000/zoom units
        double range7 = Math.min(scaledBoundary7, distance) - scaledBoundary6;
        pixelPos += (int)(range7 * 0.034 * zoom);

        if (distance <= scaledBoundary7) {
            return pixelPos;
        }

        // 8th range: 2001+ units
        double range8 = distance - scaledBoundary8;
        pixelPos += (int)(range8 * 0.017 * zoom);

        return pixelPos;
    }

    /**
     * Update data from network packet
     */
     private void markDirty() {
        this.needsSync = true;
     }


    private double calculateStoppingDistance(float speedKmh, float deceleration, float targetSpeedKmh) {
        // Convert km/h to m/s
        float speedMs = speedKmh / 3.6f;
        float targetSpeedMs = targetSpeedKmh / 3.6f;
        // Basic physics: d = (v² - u²)/(2a)
        return ((speedMs * speedMs) - (targetSpeedMs * targetSpeedMs)) / (2 * deceleration);
    }

    private int calculateAllowedSpeed(float distance, float maxDeceleration, int trackLimit) {
         if (Float.isNaN(distance) || distance < 0) distance = 0;
         distanceToBrakingPoint = 999999999;
         int distanctolimit;
         int targetspeedlimit;
        float safetyFactor = 1.2f;

        // Calculate safe speed based on distance to signal
        float safeSpeed = (float) (Math.sqrt(2 * (maxDeceleration * 0.9) * distance) * 3.6);
        distanctolimit = (int) distance;
        targetspeedlimit = 0;

        int signalBasedSpeed = (int)(safeSpeed / safetyFactor);

        // Check for speed limits from tram signs
        int limitBasedSpeed = Integer.MAX_VALUE;
        for (SpeedLimit speedLimit : cachedSpeedLimits) {
            if (speedLimit.distance() > 0 && speedLimit.distance() <= distance * 1.5) {
                float distToLimit = (float) speedLimit.distance();
                float targetSpeed = (float) speedLimit.speedLimit() / 3.6f; // Convert km/h to m/s

                float targetSpeedSq = targetSpeed * targetSpeed;
                safeSpeed = (float) (Math.sqrt(targetSpeedSq + 2 * (maxDeceleration * 0.9) * distToLimit) * 3.6);

                int adjustedLimit = (int)(safeSpeed);

                if (adjustedLimit < limitBasedSpeed) {
                    limitBasedSpeed = adjustedLimit;
                    distanctolimit = (int) speedLimit.distance();
                    targetspeedlimit = Math.min(400, (int) speedLimit.speedLimit());
                }
            }
            if(speedLimit.distance()<5){
                trackspeedlimit = Math.min(400, (int)speedLimit.speedLimit());
            }

        }
        updateBrakingDistances(trackLimit,targetspeedlimit);
        distanceToBrakingPoint = distanctolimit - (cachedServiceBrakingDist) - 100;

        // Return the most restrictive of signal-based and limit-based speeds
        return limitBasedSpeed < Integer.MAX_VALUE ?
               Math.min(signalBasedSpeed, limitBasedSpeed) :
               signalBasedSpeed;
    }

    private void updateBrakingDistances(int currentSpeed,int targetspeed) {
        float maxDeceleration = train.acceleration() * 2f * 400;

        cachedEmergencyBrakingDist = calculateStoppingDistance(currentSpeed, (float) (maxDeceleration * 1.0),targetspeed);
        cachedServiceBrakingDist = calculateStoppingDistance(currentSpeed, (float) (maxDeceleration * 0.9),targetspeed);
        cachedWarningBrakingDist = calculateStoppingDistance(currentSpeed, (float) (maxDeceleration * 0.5),targetspeed);
    }

    public record SpeedLimit(double distance, double speedLimit) {
    }

    /**
     * Synchronize ETCS data to clients
     */
    private void syncToClients() {
        // Only run on server side and when sync is needed
        if (train == null || !needsSync) return;

        // Check if it's time to sync
        long currentTime = System.currentTimeMillis();
        if (currentTime - lastSyncTime < SYNC_INTERVAL_MS) return;

        lastSyncTime = currentTime;
        needsSync = false;
        if(train.carriages.get(0).anyAvailableEntity() == null){return;}
        Level level = train.carriages.get(0).anyAvailableEntity().level();
        if (level == null || level.isClientSide()) return;

        MinecraftServer server = level.getServer();
        if (server == null) return;

        // Ahead track schematic only exists for CBTC with the display option enabled; it is
        // built fresh at sync rate from the server's authoritative route/train state.
        RouteSchematic schematic = RouteSchematic.empty();
        if (activeStmMode() == StmMode.CBTC && isCbtcShowSchematicEnabled()) {
            RouteGuidance schematicGuidance = RouteGuidanceManager.getForTrain(train);
            if (schematicGuidance != null && !schematicGuidance.valid) schematicGuidance = null;
            schematic = RouteSchematic.build(train, schematicGuidance, backward,
                    isCbtcMovingBlockEnabled());
        }

        // Create and send the sync packet, including new-route sound flag
        ETCSSyncPacket packet = new ETCSSyncPacket(
                train.id,
                distanceToSignal,
                speedLimit,
                needleRotationDegrees,
                backward,
                cachedEmergencyBrakingDist,
                cachedServiceBrakingDist,
                cachedWarningBrakingDist,
                cachedCurveIsDropping,
                cachedSpeedLimits,
                zoom,
                pendingBeepSound,
                distanceToBrakingPoint,
                toUpdate,
                cachedDistToDestination,
                cachedDestBehind,
                cachedTurnDir.toByte(),
                cachedTurnDistance,
                cachedTurn2Dir.toByte(),
                cachedTurn2Distance,
                cachedNextStation,
                Math.abs(train.speed * 20.0 * 3.6),
                schematic
        );

        // Send to all players
        RNetworking.sendToAll(packet);
        // Clear the new-route sound flag on server after sending
        pendingBeepSound = false;
    }

    public void updateFromNetwork(double distanceToSignal, double speedLimit, float needleRotation, boolean backward,
                                  double emergencyBrakingDist, double serviceBrakingDist, double warningBrakingDist,
                                  boolean curveIsDropping, List<SpeedLimit> speedLimits, int zoom,
                                  boolean newRouteSound, double distanceToBrakingPoint, boolean toUpdate,
                                  double distToDestination, boolean destBehind, byte turnDir, double turnDistance,
                                  byte turn2Dir, double turn2Distance, String nextStationName, double actualSpeedKmh,
                                  RouteSchematic schematic) {
        this.distanceToSignal = distanceToSignal;
        this.speedLimit = speedLimit;
        this.needleRotationDegrees = needleRotation;
        this.backward = backward;
        // Keep the previous speed sample so the client can estimate the acceleration for
        // extrapolating the CBTC needle between sync packets.
        if (this.syncedSpeedTimeMs > 0 && this.syncedSpeedKmh >= 0) {
            this.previousSyncedSpeedKmh = this.syncedSpeedKmh;
            this.previousSyncedSpeedTimeMs = this.syncedSpeedTimeMs;
        }
        this.syncedSpeedKmh = Math.max(0.0, actualSpeedKmh);
        this.syncedSpeedTimeMs = System.currentTimeMillis();

        // Update speed limits from network
        this.cachedSpeedLimits = new ArrayList<>(speedLimits);

        // Update the braking distances
        this.cachedEmergencyBrakingDist = emergencyBrakingDist;
        this.cachedServiceBrakingDist = serviceBrakingDist;
        this.cachedWarningBrakingDist = warningBrakingDist;
        this.cachedCurveIsDropping = curveIsDropping;
        this.zoom = zoom;
        this.distanceToBrakingPoint = distanceToBrakingPoint;
        // Trigger sound on client side if new route detected
        this.pendingBeepSound = newRouteSound;
        this.cachedDistToDestination = distToDestination;
        if (ETCSMessages.isCurrentDrive(train.id)) {
            if (destBehind && !this.cachedDestBehind) {
                ETCSMessages.push("behind", ETCSMessages.Severity.ADVISORY,
                        Component.translatable("realism.etcs.msg.dest_behind").getString(), 0);
            } else if (!destBehind) {
                ETCSMessages.clear("behind");
            }
        }
        this.cachedDestBehind = destBehind;
        this.cachedTurnDir = RouteTurnFinder.TurnDir.fromByte(turnDir);
        this.cachedTurnDistance = turnDistance;
        this.cachedTurn2Dir = RouteTurnFinder.TurnDir.fromByte(turn2Dir);
        this.cachedTurn2Distance = turn2Distance;
        this.cachedNextStation = nextStationName == null ? "" : nextStationName;
        this.cachedSchematic = schematic == null ? RouteSchematic.empty() : schematic;
        this.lastUpdateTime = System.currentTimeMillis();
        // Clear the sync flag since we just received fresh data
        this.needsSync = false;
        this.toUpdate = toUpdate;
    }

    /**
     * Save ETCS state to the train's NBT data
     */
    public CompoundTag saveToNBT() {
        if (train == null) return null;

        CompoundTag etcsData = new CompoundTag();
        etcsData.putDouble("distanceToSignal", distanceToSignal);
        etcsData.putDouble("speedLimit", speedLimit);
        etcsData.putFloat("needleRotation", needleRotationDegrees);
        etcsData.putBoolean("backward", backward);
        etcsData.putBoolean("previousBackward", previousBackward);
        etcsData.putLong("lastUpdateTime", lastUpdateTime);

        // Add braking distances and curve dropping flag
        etcsData.putDouble("emergencyBrakingDist", cachedEmergencyBrakingDist);
        etcsData.putDouble("serviceBrakingDist", cachedServiceBrakingDist);
        etcsData.putDouble("warningBrakingDist", cachedWarningBrakingDist);
        etcsData.putBoolean("curveIsDropping", cachedCurveIsDropping);
        etcsData.putDouble("allowedSpeed", cachedAllowedSpeed);
        etcsData.putInt("zoom", zoom);
        etcsData.putInt("trackspeedlimit", trackspeedlimit);
        etcsData.putDouble("distToDestination", cachedDistToDestination);
        etcsData.putBoolean("destBehind", cachedDestBehind);
        etcsData.putByte("turnDir", cachedTurnDir.toByte());
        etcsData.putDouble("turnDistance", cachedTurnDistance);
        etcsData.putByte("turn2Dir", cachedTurn2Dir.toByte());
        etcsData.putDouble("turn2Distance", cachedTurn2Distance);
        etcsData.putString("nextStation", cachedNextStation);

        // Save speed limits
        CompoundTag speedLimitsTag = new CompoundTag();
        speedLimitsTag.putInt("size", cachedSpeedLimits.size());
        for (int i = 0; i < cachedSpeedLimits.size(); i++) {
            SpeedLimit limit = cachedSpeedLimits.get(i);
            CompoundTag limitTag = new CompoundTag();
            limitTag.putDouble("distance", limit.distance());
            limitTag.putDouble("speed", limit.speedLimit());
            speedLimitsTag.put("limit" + i, limitTag);
        }
        etcsData.put("speedLimits", speedLimitsTag);

        return etcsData;
    }

    /**
     * Load ETCS state from the train's NBT data
     */
    public void loadFromNBT(CompoundTag etcsData) {
        if (train == null) return;

        this.distanceToSignal = etcsData.getDouble("distanceToSignal");
        this.speedLimit = etcsData.getDouble("speedLimit");
        this.needleRotationDegrees = etcsData.getFloat("needleRotation");
        this.backward = etcsData.getBoolean("backward");
        this.previousBackward = etcsData.getBoolean("previousBackward");
        this.lastUpdateTime = etcsData.getLong("lastUpdateTime");

        // Load braking distances and curve dropping flag
        this.cachedEmergencyBrakingDist = etcsData.getDouble("emergencyBrakingDist");
        this.cachedServiceBrakingDist = etcsData.getDouble("serviceBrakingDist");
        this.cachedWarningBrakingDist = etcsData.getDouble("warningBrakingDist");
        this.cachedCurveIsDropping = etcsData.getBoolean("curveIsDropping");
        this.cachedAllowedSpeed = etcsData.getDouble("allowedSpeed");
        this.zoom = etcsData.getInt("zoom");
        this.trackspeedlimit = etcsData.getInt("trackspeedlimit");
        this.cachedDistToDestination = etcsData.contains("distToDestination") ? etcsData.getDouble("distToDestination") : -1;
        this.cachedDestBehind = etcsData.getBoolean("destBehind");
        this.cachedTurnDir = RouteTurnFinder.TurnDir.fromByte(etcsData.getByte("turnDir"));
        this.cachedTurnDistance = etcsData.contains("turnDistance") ? etcsData.getDouble("turnDistance") : -1;
        this.cachedTurn2Dir = RouteTurnFinder.TurnDir.fromByte(etcsData.getByte("turn2Dir"));
        this.cachedTurn2Distance = etcsData.contains("turn2Distance") ? etcsData.getDouble("turn2Distance") : -1;
        this.cachedNextStation = etcsData.contains("nextStation") ? etcsData.getString("nextStation") : "";

        // Load speed limits
        if (etcsData.contains("speedLimits")) {
            CompoundTag speedLimitsTag = etcsData.getCompound("speedLimits");
            int size = speedLimitsTag.getInt("size");
            this.cachedSpeedLimits = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                CompoundTag limitTag = speedLimitsTag.getCompound("limit" + i);
                double distance = limitTag.getDouble("distance");
                double speed = limitTag.getDouble("speed");
                this.cachedSpeedLimits.add(new SpeedLimit(distance, speed));
            }
        }
    }

    private void sendKeysToServer() {
        boolean plusKeyDown = InputConstants.isKeyDown(Minecraft.getInstance().getWindow().getWindow(), InputConstants.KEY_EQUALS);
        boolean minusKeyDown = InputConstants.isKeyDown(Minecraft.getInstance().getWindow().getWindow(), InputConstants.KEY_MINUS);
        long currentTime = System.currentTimeMillis();

        // Detect key press events (transition from not pressed to pressed)
        if (plusKeyDown && !plusKeyWasDown && currentTime - lastKeyPressTime > KEY_COOLDOWN_MS) {
            RNetworking.sendToServer(new SteerDirectionPacket(PLUS));
            lastKeyPressTime = currentTime;
        } else if (minusKeyDown && !minusKeyWasDown && currentTime - lastKeyPressTime > KEY_COOLDOWN_MS) {
            RNetworking.sendToServer(new SteerDirectionPacket(MINUS));
            lastKeyPressTime = currentTime;
        } else if (!plusKeyDown && !minusKeyDown) {
            // Only send NONE when both keys are released
            RNetworking.sendToServer(new SteerDirectionPacket(NONE));
        }

        // Update previous key states
        plusKeyWasDown = plusKeyDown;
        minusKeyWasDown = minusKeyDown;
    }

    private void ReciveKeys() {
        Optional<UUID> controllingPlayerUuid = train.carriages.stream()
                .flatMap(carriage -> {
                    CarriageContraptionEntity entity = carriage.anyAvailableEntity();
                    return entity != null ? Stream.of(entity.getControllingPlayer()) : Stream.empty();
                })
                .filter(Optional::isPresent)
                .map(Optional::get)
                .findFirst();

        if (controllingPlayerUuid.isEmpty()) return;

        SteerDirectionPacket.KeyPressType currentKeyPress = SteerDirectionPacket.getPlayerKeyPress(controllingPlayerUuid.get());
        if (zoom == 0){
            zoom = 1;
        }
        // Only process key press once
        switch (currentKeyPress) {
            case PLUS:
                if (zoom < 4) {
                    zoom *= 2;
                    // Reset key state after processing
                    SteerDirectionPacket.setPlayerKeyPresses(controllingPlayerUuid.get(), NONE);
                }
                break;
            case MINUS:
                if (zoom > 1) {
                    zoom /= 2;
                    // Reset key state after processing
                    SteerDirectionPacket.setPlayerKeyPresses(controllingPlayerUuid.get(), NONE);
                }
                break;
        }
    }
}
