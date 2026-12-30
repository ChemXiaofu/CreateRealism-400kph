package net.Realism.gui;

import com.mojang.blaze3d.platform.InputConstants;
import de.mrjulsen.mcdragonlib.client.gui.events.DLGuiStandardEvents;
import de.mrjulsen.mcdragonlib.client.gui.widgets.base.DLGuiComponent;
import de.mrjulsen.mcdragonlib.client.gui.widgets.base.DLWindow;
import de.mrjulsen.mcdragonlib.client.gui.widgets.base.DLWindowManager;
import de.mrjulsen.mcdragonlib.client.gui.widgets.components.DLTooltip;
import de.mrjulsen.mcdragonlib.client.util.DLGuiGraphics;
import de.mrjulsen.mcdragonlib.client.util.GuiUtils;
import de.mrjulsen.mcdragonlib.util.DLColor;
import de.mrjulsen.mcdragonlib.util.TextUtils;
import de.mrjulsen.mcdragonlib.util.math.Rectangle;
import net.Realism.Interfaces.ITrainInterface;
import net.Realism.RNetworking;
import net.Realism.config.RealismConfig;
import net.Realism.network.SteerDirectionPacket;
import net.Realism.trains.StmMode;
import net.Realism.trains.etcs.Cbtc;
import net.Realism.trains.etcs.ETCS;
import net.Realism.trains.etcs.ETCSMessages;
import net.Realism.trains.etcs.ETCSsounds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWCharCallback;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The focused ETCS cab screen: the very same driver-machine interface that the HUD overlay
 * draws, enlarged and centered, wrapped in a bezel so it reads as a physical cab display.
 * <p>
 * There is exactly one DMI render ({@link ETCS#renderFocused}); this window adds invisible
 * soft-key hit zones over the bezel buttons already baked into the texture. Right column,
 * top to bottom: zoom out, zoom in, menu up, menu down. Bottom row, left to right: Main
 * (back to the default screen), two unassigned keys, route guidance settings, train
 * settings. The two keys above the bottom row scroll the message window, and the knob
 * glyph at the bottom right accepts/enters a menu selection.
 * <p>
 * Escape or leaving the controls closes the window.
 */
public class ETCSGui extends DLWindow {

    /** DMI texture size (constant across all etcszoom variants). */
    public static final int DMI_WIDTH = 536;
    public static final int DMI_HEIGHT = 401;
    /** Bezel thickness drawn around the glass, in window units. */
    private static final int BEZEL = 6;

    private static final int AMBER = 0xFFFFB300;
    private static final int BEZEL_DARK = 0xFF07080A;
    private static final int BEZEL_EDGE = 0xFF262B33;
    private static final int GLASS_EDGE = 0xFF0B0D11;

    private static boolean openInstance = false;
    /** Train shown by the open cab screen, or null while it is closed. */
    private static ITrainInterface openTrain;
    /** Set when ESC closed the screen; cleared once the key is physically released. */
    private static boolean escapeClosedGui = false;
    /**
     * Vanilla/minecraft char callback saved while the cab screen is open. CJK IME commits do
     * not reach DragonLib's CharTypeEvent reliably, so non-ASCII input is captured directly
     * from GLFW's char callback while ASCII input still flows through the saved callback.
     */
    private static GLFWCharCallback previousCharCallback;
    private static boolean charCallbackInstalled = false;
    private static long charCallbackWindow = 0L;
    /**
     * Invisible vanilla EditBox matched to the DMI search bar while the station list is open.
     * IME controllers (e.g. IMBlocker) detect a focused, rendered EditBox to enable CJK input;
     * actual text still flows through ETCS and the GLFW char callback.
     */
    private static EditBox imeAnchor;
    /** Display scale of the focused screen. */
    private static final double focusedScale = 0.5;

    private final ITrainInterface rtrain;
    private DisplayComponent display;
    /** Whether the CBTC ahead-schematic strip currently extends the focused window. */
    private boolean schematicStripShown = false;
    private final List<SoftKey> softKeys = new ArrayList<>();
    /** DragonLib reports GLFW repeats as presses, so track Enter until its release event. */
    private final Set<Integer> heldEnterKeys = new HashSet<>();
    /** Debounces the keyboard zoom keys against GLFW key-repeat. */
    private long lastZoomKeyTime = 0;
    private static final long ZOOM_KEY_COOLDOWN_MS = 250;

    public static boolean isOpen() {
        return openInstance;
    }

    /** Safety net for paths that never dispatch a CloseEvent (disconnect, world change). */
    public static void forceClose() {
        if (openTrain != null) {
            ETCS etcs = openTrain.realism$getETCS();
            if (etcs != null) {
                etcs.closeRouteSettings();
                etcs.closeCbtcMenu();
                etcs.cancelLevel3Pending();
            }
        }
        openInstance = false;
        openTrain = null;
        escapeClosedGui = false;
        uninstallImeCharCallback();
        releaseImeAnchor();
    }

    private static void releaseImeAnchor() {
        if (imeAnchor != null) {
            imeAnchor.setFocused(false);
            imeAnchor = null;
        }
    }

    private void installImeCharCallback() {
        long window = Minecraft.getInstance().getWindow().getWindow();
        if (window == 0L || charCallbackInstalled) return;
        previousCharCallback = GLFW.glfwSetCharCallback(window, (w, codePoint) -> {
            ETCS etcs = etcs();
            if (etcs != null && etcs.isRouteStationListOpen() && codePoint > 127
                    && !Character.isISOControl(codePoint)) {
                etcs.routeSettingsTypeText(new String(Character.toChars(codePoint)));
                return;
            }
            GLFWCharCallback previous = previousCharCallback;
            if (previous != null) previous.invoke(w, codePoint);
        });
        charCallbackWindow = window;
        charCallbackInstalled = true;
    }

    private static void uninstallImeCharCallback() {
        if (!charCallbackInstalled) return;
        long window = Minecraft.getInstance().getWindow().getWindow();
        if (window != 0L && charCallbackWindow == window) {
            GLFW.glfwSetCharCallback(window, previousCharCallback);
        }
        previousCharCallback = null;
        charCallbackWindow = 0L;
        charCallbackInstalled = false;
    }

    /**
     * Create stops train control whenever the raw ESC key is down. The cab screen consumes
     * the ESC press that closes it, so that press must not also release the controls; only
     * the next press (after ESC has been released and pressed again) does, as usual.
     */
    public static boolean shouldSuppressEscapeForTrainControl() {
        if (openInstance) return true;
        if (!escapeClosedGui) return false;
        if (!isEscapeDown()) {
            escapeClosedGui = false;
            return false;
        }
        return true;
    }

    /**
     * Create polls the physical keys for train control even while a screen is open. The
     * station search owns the keyboard, so typing in it must not drive the train. The other
     * cab screen pages take no text and leave the driving keys active.
     */
    public static boolean shouldSuppressTrainControlKeys() {
        if (!openInstance || openTrain == null) return false;
        ETCS etcs = openTrain.realism$getETCS();
        return etcs != null && etcs.isRouteStationListOpen();
    }

    private static boolean isEscapeDown() {
        return InputConstants.isKeyDown(Minecraft.getInstance().getWindow().getWindow(), GLFW.GLFW_KEY_ESCAPE);
    }

    public ETCSGui(DLWindowManager manager, ITrainInterface rtrain) {
        super(manager);
        this.rtrain = rtrain;

        windowSpawnPosition.set(WindowPosition.CENTER);
        pauseGame.set(false);
        // The cab screen is a live display: singleplayer must keep ticking so the train,
        // zoom requests and message countdowns continue while it is open.
        manager.setPauseScreen(false);
        applyScale();
        openInstance = true;
        openTrain = rtrain;

        addEventListener(DLGuiStandardEvents.CloseEvent.class, (src, e) -> {
            openInstance = false;
            openTrain = null;
            uninstallImeCharCallback();
            releaseImeAnchor();
            // ESC closes the screen through DragonLib; remember that this press belongs to
            // the cab screen so Create does not treat it as "release the train controls".
            escapeClosedGui = isEscapeDown();
            heldEnterKeys.clear();
            ETCS etcs = etcs();
            if (etcs != null) {
                etcs.closeRouteSettings();
                etcs.closeCbtcMenu();
                etcs.cancelLevel3Pending();
            }
            return false;
        });
        display = addComponent(new DisplayComponent(
                BEZEL, BEZEL,
                (int) Math.ceil(DMI_WIDTH * focusedScale),
                (int) Math.ceil(DMI_HEIGHT * focusedScale)));
        ETCS initial = etcs();
        updateStripLayout(initial != null && initial.getActiveStmMode() == StmMode.CBTC
                && initial.isCbtcShowSchematicEnabled());

        // Keyboard zoom shortcut. Key events reach the window manager (and the focused
        // component), never windows themselves, so the listener lives on the manager.
        manager.addEventListener(DLGuiStandardEvents.KeyPressEvent.class, (src, e) -> {
            if (!isOpen()) {
                return false;
            }
            // No component on this screen owns the keyboard (the bezel keys are mouse-only),
            // so key shortcuts stay active even after a soft key was clicked and focused.
            ETCS etcs = etcs();
            if (etcs != null && etcs.isRouteSettingsOpen()) {
                // The station list owns the keyboard: type to filter, backspace to erase.
                if (etcs.isRouteStationListOpen()) {
                    if (e.keyCode() == GLFW.GLFW_KEY_BACKSPACE) {
                        etcs.routeSettingsBackspace();
                        return true;
                    }
                    // Paste UTF-8 text (e.g. a Chinese station name) from the clipboard.
                    if (e.keyCode() == GLFW.GLFW_KEY_V && (e.modifiers() & GLFW.GLFW_MOD_CONTROL) != 0) {
                        String clipboard = GLFW.glfwGetClipboardString(Minecraft.getInstance().getWindow().getWindow());
                        if (clipboard != null) etcs.routeSettingsTypeText(clipboard);
                        return true;
                    }
                    if (acceptEnterKey(e.keyCode())) return true;
                    return false;
                }
                // Menu pages: ENTER confirms the highlighted entry.
                if (acceptEnterKey(e.keyCode())) return true;
                return false;
            }
            // Pending ETCS level switch: confirm key applies it inside the 10 second window.
            if (etcs != null && etcs.isLevel3ConfirmPending() && acceptEnterKey(e.keyCode())) return true;
            long now = System.currentTimeMillis();
            if (e.keyCode() == GLFW.GLFW_KEY_EQUAL || e.keyCode() == GLFW.GLFW_KEY_KP_ADD) {
                if (now - lastZoomKeyTime >= ZOOM_KEY_COOLDOWN_MS) {
                    lastZoomKeyTime = now;
                    zoom(true);
                }
                return true;
            } else if (e.keyCode() == GLFW.GLFW_KEY_MINUS || e.keyCode() == GLFW.GLFW_KEY_KP_SUBTRACT) {
                if (now - lastZoomKeyTime >= ZOOM_KEY_COOLDOWN_MS) {
                    lastZoomKeyTime = now;
                    zoom(false);
                }
                return true;
            }
            return false;
        });
        manager.addEventListener(DLGuiStandardEvents.KeyReleaseEvent.class, (src, e) -> {
            heldEnterKeys.remove(e.keyCode());
            return false;
        });

        // ASCII characters from DragonLib go into the station search box; non-ASCII (CJK IME)
        // characters are captured by the GLFW char callback below to avoid double insertion.
        installImeCharCallback();
        manager.addEventListener(DLGuiStandardEvents.CharTypeEvent.class, (src, e) -> {
            ETCS etcs = etcs();
            if (etcs == null || !etcs.isRouteStationListOpen()) return false;
            if (e.codePoint() > 127) return false;
            etcs.routeSettingsType(e.codePoint());
            return true;
        });

        // Soft keys: hit zones over the bezel buttons baked into the DMI texture.
        // Right edge (top to bottom): zoom out, zoom in, menu up, menu down.
        addSoftKey(492, 80, 32, 52, "zoom_out", () -> zoom(false));
        addSoftKey(492, 132, 32, 53, "zoom_in", () -> zoom(true));
        addSoftKey(492, 185, 32, 51, "select_up", () -> menuMove(-1));
        addSoftKey(492, 236, 32, 51, "select_down", () -> menuMove(1));
        // Bottom row of the bezel, left to right.
        addSoftKey(10, 353, 51, 37, "main", this::mainKey);
        addSoftKey(61, 353, 50, 37, "override", () -> { });
        addSoftKey(111, 353, 52, 37, "data_view", () -> { });
        addSoftKey(163, 353, 54, 37, "route_settings", this::openRouteSettings);
        addSoftKey(217, 353, 48, 37, "train_settings", this::openTrainSettings);
        addSoftKey(265, 353, 53, 37, "stm", this::openStmSettings);
        // Message scrolling, above the bottom row.
        addSoftKey(243, 289, 34, 33, "scroll_up", () -> scrollMessages(1));
        addSoftKey(243, 322, 34, 31, "scroll_down", () -> scrollMessages(-1));
        // Fifth key at the bottom of the right column: accept / enter.
        SoftKey enterKey = addSoftKey(493, 288, 30, 41, "enter", this::menuAccept);
        // Yellow frame on the confirm key while an ETCS level switch waits for confirmation.
        enterKey.setHighlight(() -> {
            ETCS etcs = etcs();
            return etcs != null && etcs.isLevel3ConfirmPending();
        });
        // Speedometer unit label (kph/mph): the hit zone is the whole DMI cell (x10-60,
        // y215-244) around the small label, so hover highlights the full button box.
        addSoftKey(10, 215, 50, 30, "speed_unit", this::toggleSpeedUnit);
        // ETCS level marker (level cell x11-59, y245-281): L2 <-> Hybrid L3 proposal. Only
        // active in native ETCS, where the level cell is shown.
        addEtcsSoftKey(11, 245, 49, 37, "level", this::toggleEtcsLevel);

        // CBTC has its own screen and its own bottom menu bar (drawn by Cbtc), so its hit zones
        // replace the ETCS bezel keys above while the train is in CBTC mode.
        addCbtcSoftKey(Cbtc.MENU_X, Cbtc.MENU_Y, Cbtc.MENU_W, Cbtc.MENU_H, "cbtc_menu",
                this::toggleCbtcMenu);
        addCbtcSoftKey(Cbtc.BTN_MAIN_X, Cbtc.BTN_Y, Cbtc.BTN_MAIN_W, Cbtc.BTN_H, "main", this::mainKey);
        addCbtcSoftKey(Cbtc.BTN_ROUTE_X, Cbtc.BTN_Y, Cbtc.BTN_ROUTE_W, Cbtc.BTN_H, "route_settings",
                this::openRouteSettings);
        addCbtcSoftKey(Cbtc.BTN_TRAIN_X, Cbtc.BTN_Y, Cbtc.BTN_TRAIN_W, Cbtc.BTN_H, "train_settings",
                this::openTrainSettings);
        addCbtcSoftKey(Cbtc.BTN_STM_X, Cbtc.BTN_Y, Cbtc.BTN_STM_W, Cbtc.BTN_H, "stm",
                this::openStmSettings);
        addCbtcSoftKey(Cbtc.BTN_UP_X, Cbtc.BTN_Y, Cbtc.BTN_NAV_W, Cbtc.BTN_H, "select_up",
                () -> menuMove(-1));
        addCbtcSoftKey(Cbtc.BTN_DOWN_X, Cbtc.BTN_Y, Cbtc.BTN_NAV_W, Cbtc.BTN_H, "select_down",
                () -> menuMove(1));
        addCbtcSoftKey(Cbtc.BTN_OK_X, Cbtc.BTN_Y, Cbtc.BTN_NAV_W, Cbtc.BTN_H, "enter",
                this::menuAccept);
        addCbtcSoftKey(Cbtc.BTN_ATO_X, Cbtc.BTN_Y, Cbtc.BTN_ATO_W, Cbtc.BTN_H, "ato",
                this::toggleCbtcAto);
        refreshSoftKeyModes();
    }

    /** Shows the ETCS bezel keys or the CBTC bar keys, depending on the active control system. */
    private void refreshSoftKeyModes() {
        ETCS etcs = etcs();
        StmMode mode = etcs != null ? etcs.getActiveStmMode() : null;
        boolean cbtc = mode == StmMode.CBTC;
        boolean etcsNative = mode != null && mode.isEtcs();
        for (SoftKey sk : softKeys) {
            switch (sk.mode) {
                case SoftKey.MODE_CBTC_ONLY -> sk.setActive(cbtc);
                case SoftKey.MODE_ETCS_ONLY -> sk.setActive(etcsNative);
                case SoftKey.MODE_NOT_CBTC -> sk.setActive(!cbtc);
                default -> sk.setActive(true);
            }
        }
    }

    @Override
    public void renderBackLayer(DLGuiGraphics g, double mouseX, double mouseY, Rectangle renderBounds) {
        super.renderBackLayer(g, mouseX, mouseY, renderBounds);
        // Physical bezel: dark housing with a subtly houselit edge around the glass.
        int w = width();
        int h = height();
        GuiUtils.fill(g, 0, 0, w, h, DLColor.fromInt(BEZEL_DARK));
        GuiUtils.fill(g, 0, 0, w, 1, DLColor.fromInt(BEZEL_EDGE));
        GuiUtils.fill(g, 0, h - 1, w, 1, DLColor.fromInt(BEZEL_EDGE));
        GuiUtils.fill(g, 0, 0, 1, h, DLColor.fromInt(BEZEL_EDGE));
        GuiUtils.fill(g, w - 1, 0, 1, h, DLColor.fromInt(BEZEL_EDGE));
        GuiUtils.fill(g, BEZEL - 1, BEZEL - 1, w - 2 * BEZEL + 2, 1, DLColor.fromInt(GLASS_EDGE));
        GuiUtils.fill(g, BEZEL - 1, h - BEZEL, w - 2 * BEZEL + 2, 1, DLColor.fromInt(GLASS_EDGE));
        GuiUtils.fill(g, BEZEL - 1, BEZEL - 1, 1, h - 2 * BEZEL + 2, DLColor.fromInt(GLASS_EDGE));
        GuiUtils.fill(g, w - BEZEL, BEZEL - 1, 1, h - 2 * BEZEL + 2, DLColor.fromInt(GLASS_EDGE));
    }

    /**
     * Extends the focused window and its display surface downwards when the CBTC ahead-track
     * schematic strip is visible, keeping the window centered on screen. Soft keys stay anchored
     * to the DMI origin so their hit zones remain correct.
     */
    private void updateStripLayout(boolean show) {
        if (show == schematicStripShown) return;
        schematicStripShown = show;
        int bw = (int) Math.ceil(DMI_WIDTH * focusedScale);
        int bh = (int) Math.ceil((DMI_HEIGHT + (show ? Cbtc.SCHEMATIC_HEIGHT : 0)) * focusedScale);
        int w = bw + 2 * BEZEL;
        int h = bh + 2 * BEZEL;
        setSize(w, h);
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getWindow() != null) {
            int screenW = mc.getWindow().getGuiScaledWidth();
            int screenH = mc.getWindow().getGuiScaledHeight();
            setX((screenW - w) / 2.0);
            setY((screenH - h) / 2.0);
        }
        if (display != null) {
            display.setSize(bw, bh);
        }
    }

    /** Places the window, the DMI surface and all soft keys for the current focused scale. */
    private void applyScale() {
        int bw = (int) Math.ceil(DMI_WIDTH * focusedScale);
        int bh = (int) Math.ceil(DMI_HEIGHT * focusedScale);
        setSize(bw + 2 * BEZEL, bh + 2 * BEZEL);
        if (display != null) {
            display.setSize(bw, bh);
            // Shift soft keys so they keep hovering the same bezel buttons at any scale.
            for (SoftKey sk : softKeys) {
                sk.refit(focusedScale);
            }
        }
    }

    private ETCS etcs() {
        return rtrain != null ? rtrain.realism$getETCS() : null;
    }

    private void zoom(boolean plus) {
        RNetworking.sendToServer(new SteerDirectionPacket(plus
                ? SteerDirectionPacket.KeyPressType.PLUS
                : SteerDirectionPacket.KeyPressType.MINUS));
        ETCSsounds.playBeepSound();
    }

    /** Speedometer label: switches the whole DMI between km/h and mph (ETCS only; STM is metric). */
    private void toggleSpeedUnit() {
        ETCS etcs = etcs();
        if (etcs != null && !etcs.getActiveStmMode().isEtcs()) return;
        RealismConfig.CLIENT.ETCSMPH.set(!RealismConfig.CLIENT.ETCSMPH.get());
        RealismConfig.CLIENT_SPEC.save();
        ETCSsounds.playBeepSound();
    }

    /** Right-column arrows: move the selection (or adjust the margin in the CBTC menu). */
    private void menuMove(int delta) {
        ETCS etcs = etcs();
        if (etcs == null) return;
        if (etcs.isCbtcMenuOpen()) {
            etcs.cbtcMenuMove(delta);
            ETCSsounds.playBeepSound();
            return;
        }
        if (!etcs.isRouteSettingsOpen()) return;
        etcs.routeSettingsMove(delta);
        ETCSsounds.playBeepSound();
    }

    /** Accepts once per physical Enter press; GLFW repeat events only consume the key. */
    private boolean acceptEnterKey(int keyCode) {
        if (keyCode != GLFW.GLFW_KEY_ENTER && keyCode != GLFW.GLFW_KEY_KP_ENTER) return false;
        if (heldEnterKeys.add(keyCode)) menuAccept();
        return true;
    }

    /** Knob glyph at the bottom right: accepts the highlighted menu entry. */
    private void menuAccept() {
        ETCS etcs = etcs();
        if (etcs == null) return;
        if (etcs.isCbtcMenuOpen()) {
            etcs.cbtcMenuAccept();
            ETCSsounds.playBeepSound();
            return;
        }
        // No menu open: a pending ETCS level switch is confirmed with this key.
        if (!etcs.isRouteSettingsOpen() && etcs.confirmLevel3Pending()) {
            ETCSsounds.playBeepSound();
            return;
        }
        if (!etcs.isRouteSettingsOpen()) return;
        etcs.routeSettingsAccept();
        ETCSsounds.playBeepSound();
    }

    private void openRouteSettings() {
        ETCS etcs = etcs();
        if (etcs == null) return;
        etcs.openRouteSettings();
        ETCSsounds.playBeepSound();
    }

    /**
     * Main key: returns from the route settings page to the default screen, and from the
     * default screen back to the compact HUD.
     */
    private void mainKey() {
        ETCS etcs = etcs();
        if (etcs != null && etcs.isCbtcMenuOpen()) {
            etcs.closeCbtcMenu();
            ETCSsounds.playBeepSound();
        } else if (etcs != null && etcs.isTrainSettingsEditing()) {
            etcs.cancelTrainSettingsEdit();
            ETCSsounds.playBeepSound();
        } else if (etcs != null && etcs.isRouteSettingsOpen()) {
            etcs.closeRouteSettings();
            ETCSsounds.playBeepSound();
        } else {
            closeFocused();
        }
    }

    private void scrollMessages(int delta) {
        ETCSMessages.scroll(delta);
        ETCSsounds.playBeepSound();
    }

    /** CBTC MENU key: opens / closes CBTC's own settings menu (block system, safety margin). */
    private void toggleCbtcMenu() {
        ETCS etcs = etcs();
        if (etcs == null) return;
        etcs.toggleCbtcMenu();
        ETCSsounds.playBeepSound();
    }

    /** CBTC ATO key: engages / disengages automatic train operation. */
    private void toggleCbtcAto() {
        ETCS etcs = etcs();
        if (etcs == null) return;
        etcs.toggleCbtcAto();
        ETCSsounds.playBeepSound();
    }

    /** ETCS level marker: propose switching between L2 and Hybrid L3; the confirm key applies it. */
    private void toggleEtcsLevel() {
        ETCS etcs = etcs();
        if (etcs == null) return;
        etcs.proposeEtcsLevel3Toggle();
        ETCSsounds.playBeepSound();
    }

    /** Wrench key: the train settings live in the same right-hand DMI panel. */
    private void openTrainSettings() {
        ETCS etcs = etcs();
        if (etcs == null) return;
        etcs.openTrainSettingsPage();
        ETCSsounds.playBeepSound();
    }

    /** STM key: switch the active train control / STM transmission module. */
    private void openStmSettings() {
        ETCS etcs = etcs();
        if (etcs == null) return;
        etcs.openStmSettingsPage();
        ETCSsounds.playBeepSound();
    }

    private void closeFocused() {
        getAssignedModal().filter(id -> getWindowManager() != null && getWindowManager().hasModal(id))
                .ifPresent(id -> getWindowManager().closeModal(id));
    }

    /** ETCS bezel key: hidden and click-through while CBTC draws its own screen and keys. */
    private SoftKey addSoftKey(double dmiX, double dmiY, double dmiW, double dmiH, String key, Runnable action) {
        return addSoftKey(dmiX, dmiY, dmiW, dmiH, key, action, SoftKey.MODE_NOT_CBTC);
    }

    /** CBTC-only key: invisible and click-through while any ETCS/STM screen is active. */
    private SoftKey addCbtcSoftKey(double dmiX, double dmiY, double dmiW, double dmiH, String key,
                                   Runnable action) {
        return addSoftKey(dmiX, dmiY, dmiW, dmiH, key, action, SoftKey.MODE_CBTC_ONLY);
    }

    /** ETCS-only key: invisible and click-through while any STM / CBTC screen is active. */
    private SoftKey addEtcsSoftKey(double dmiX, double dmiY, double dmiW, double dmiH, String key,
                                   Runnable action) {
        return addSoftKey(dmiX, dmiY, dmiW, dmiH, key, action, SoftKey.MODE_ETCS_ONLY);
    }

    private SoftKey addSoftKey(double dmiX, double dmiY, double dmiW, double dmiH, String key,
                               Runnable action, int mode) {
        SoftKey k = new SoftKey(dmiX, dmiY, dmiW, dmiH, action, key, mode);
        k.refit(focusedScale);
        addComponent(k);
        softKeys.add(k);
        return k;
    }

    /**
     * A click zone over one of the bezel buttons baked into the DMI texture. Invisible
     * unless hovered or pressed, so the HUD and the focused screen stay pixel-identical
     * when no pointer is on the display - like a real screen, keys light up only when used.
     */
    private static class SoftKey extends DLGuiComponent {

        static final int MODE_ALWAYS = 0;
        static final int MODE_CBTC_ONLY = 1;
        static final int MODE_ETCS_ONLY = 2;
        static final int MODE_NOT_CBTC = 3;

        /** Key geometry in DMI texture units, refitted into window units by {@link #refit(double)}. */
        private final double dmiX, dmiY, dmiW, dmiH;
        private final Runnable action;
        private final int mode;
        private boolean active = true;
        private long pressedUntil = 0;
        /** Optional persistent highlight (amber frame), e.g. the confirm key while a switch waits. */
        private java.util.function.BooleanSupplier highlight;

        SoftKey(double dmiX, double dmiY, double dmiW, double dmiH, Runnable action, String key,
                int mode) {
            super(0, 0, (int) (dmiW), (int) (dmiH));
            this.dmiX = dmiX;
            this.dmiY = dmiY;
            this.dmiW = dmiW;
            this.dmiH = dmiH;
            this.action = action;
            this.mode = mode;
            tooltip.set(new DLTooltip(
                    List.of(TextUtils.text(Component.translatable("realism.gui.etcs.key." + key).getString())), 160));
            addEventListener(DLGuiStandardEvents.ClickEvent.class, (src, e) -> {
                if (!active) return false;
                pressedUntil = System.currentTimeMillis() + 140;
                action.run();
                return true;
            });
        }

        void refit(double scale) {
            if (!active) return;
            setPosition(BEZEL + (int) Math.floor(dmiX * scale), BEZEL + (int) Math.floor(dmiY * scale));
            setSize((int) Math.ceil(dmiW * scale), (int) Math.ceil(dmiH * scale));
        }

        void setHighlight(java.util.function.BooleanSupplier highlight) {
            this.highlight = highlight;
        }

        /** Moves an inactive key out of the window so it neither draws nor captures clicks. */
        void setActive(boolean active) {
            if (this.active == active) return;
            this.active = active;
            if (active) {
                refit(focusedScale);
            } else {
                setPosition(-10000, -10000);
                setSize(1, 1);
            }
        }

        private boolean hovered() {
            if (!active) return false;
            double mx = getLocalMouseX();
            double my = getLocalMouseY();
            return mx >= 0 && my >= 0 && mx < width() && my < height();
        }

        @Override
        public void renderMainLayer(DLGuiGraphics graphics, double mouseX, double mouseY, Rectangle renderBounds) {
            if (!active) return;
            boolean isPressed = System.currentTimeMillis() < pressedUntil;
            boolean forcedHighlight = highlight != null && highlight.getAsBoolean();
            if (hovered()) {
                int alpha = isPressed ? 0x40 : 0x22;
                DLColor tint = DLColor.fromInt((alpha << 24) | (AMBER & 0xFFFFFF));
                GuiUtils.fill(graphics, 0, 0, width(), height(), tint);
            } else if (isPressed) {
                GuiUtils.fill(graphics, 0, 0, width(), height(), DLColor.fromInt((0x30 << 24) | (AMBER & 0xFFFFFF)));
            }
            if (forcedHighlight) {
                GuiUtils.fill(graphics, 0, 0, width(), height(), DLColor.fromInt((0x18 << 24) | (AMBER & 0xFFFFFF)));
            }
            if (hovered() || isPressed) {
                GuiUtils.fill(graphics, 0, 0, width(), 1, DLColor.fromInt(AMBER));
                GuiUtils.fill(graphics, 0, height() - 1, width(), 1, DLColor.fromInt(AMBER));
                GuiUtils.fill(graphics, 0, 0, 1, height(), DLColor.fromInt(AMBER));
                GuiUtils.fill(graphics, width() - 1, 0, 1, height(), DLColor.fromInt(AMBER));
            }
            if (forcedHighlight) {
                // Thicker amber frame: the key has to be confirmed within the switch window.
                int t = 2;
                GuiUtils.fill(graphics, 0, 0, width(), t, DLColor.fromInt(AMBER));
                GuiUtils.fill(graphics, 0, height() - t, width(), t, DLColor.fromInt(AMBER));
                GuiUtils.fill(graphics, 0, 0, t, height(), DLColor.fromInt(AMBER));
                GuiUtils.fill(graphics, width() - t, 0, t, height(), DLColor.fromInt(AMBER));
            }
        }
    }

    /**
     * The glass of the display: renders the one shared DMI ({@link ETCS#renderFocused})
     * at the component origin, scaled to the focused size.
     */
    private class DisplayComponent extends DLGuiComponent {

        DisplayComponent(int x, int y, int w, int h) {
            super(x, y, w, h);
            // Rows of the route guidance / train settings pages are directly clickable.
            // Soft keys sit on top of the glass and consume their own clicks first.
            addEventListener(DLGuiStandardEvents.ClickEvent.class, (src, e) -> {
                ETCS etcs = etcs();
                if (etcs == null) return false;
                double dmiX = e.mouseX() / focusedScale;
                double dmiY = e.mouseY() / focusedScale;
                boolean consumed = etcs.cbtcMenuClick(dmiX, dmiY) || etcs.routeSettingsClick(dmiX, dmiY);
                if (!consumed) {
                    return false;
                }
                ETCSsounds.playBeepSound();
                return true;
            });
        }

        @Override
        public void renderMainLayer(DLGuiGraphics graphics, double mouseX, double mouseY, Rectangle renderBounds) {
            ETCS etcs = rtrain != null ? rtrain.realism$getETCS() : null;
            if (etcs == null) {
                return;
            }
            GuiGraphics g = graphics.graphics();
            g.pose().pushPose();
            GuiUtils.fill(graphics, 0, 0, width(), height(), DLColor.fromInt(GLASS_EDGE));
            etcs.renderFocused(g, 0, 0, focusedScale);
            g.pose().popPose();
        }

        /**
         * The SCREEN_SPACE layer renders without component translation, so the native EditBox
         * is drawn at screen coordinates and its caret lines up with the DMI search cursor.
         */
        @Override
        public void renderOnScreen(DLGuiGraphics graphics, double mouseX, double mouseY) {
            ETCS etcs = etcs();
            if (imeAnchor != null && etcs != null && etcs.isRouteStationListOpen()) {
                imeAnchor.render(graphics.graphics(), (int) mouseX, (int) mouseY, 0.0F);
            }
        }

        /** Focus the invisible vanilla text field so IME controllers enable CJK input. */
        private void syncImeAnchor(ETCS etcs) {
            if (etcs == null || !etcs.isRouteStationListOpen()) {
                releaseImeAnchor();
                return;
            }
            int x = (int) Math.round(getXOnScreen() + (ETCS.searchBarDmiX() + 6) * focusedScale);
            int y = (int) Math.round(getYOnScreen() + (ETCS.searchBarDmiY() + 6) * focusedScale);
            int w = Math.max(1, (int) Math.round((ETCS.searchBarDmiWidth() - 12) * focusedScale));
            int h = Math.max(1, (int) Math.round(ETCS.searchBarDmiHeight() * focusedScale));
            // 1.20.1 AbstractWidget has no setHeight; the height is fixed at construction.
            if (imeAnchor == null) {
                EditBox box = new EditBox(Minecraft.getInstance().font, x, y, w, h, CommonComponents.EMPTY);
                box.setBordered(false);
                box.setMaxLength(0);
                box.setValue("");
                imeAnchor = box;
            }
            imeAnchor.setX(x);
            imeAnchor.setY(y);
            imeAnchor.setWidth(w);
            imeAnchor.setVisible(true);
            if (!imeAnchor.isFocused()) {
                imeAnchor.setFocused(true);
            }
            imeAnchor.tick();
        }

        @Override
        public void tick() {
            super.tick();
            // The screen dies with its power source: switching ETCS off or losing the train
            // takes the display down instead of leaving a frozen image.
            ETCS etcs = rtrain != null ? rtrain.realism$getETCS() : null;
            syncImeAnchor(etcs);
            refreshSoftKeyModes();
            updateStripLayout(etcs != null && etcs.getActiveStmMode() == StmMode.CBTC
                    && etcs.isCbtcShowSchematicEnabled());
            if (etcs == null || !etcs.toUpdate
                    || !RealismConfig.CLIENT.ETCSEnable.get()
                    || !RealismConfig.COMMON.GlobalETCSEnable.get()) {
                closeFocused();
            }
        }
    }
}
