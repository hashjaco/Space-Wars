package com.hashimjacobs.spacecase.scene;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.function.Predicate;

import javafx.animation.Animation;
import javafx.animation.AnimationTimer;
import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.ParallelTransition;
import javafx.animation.TranslateTransition;
import javafx.application.ConditionalFeature;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.util.Duration;

import com.hashimjacobs.spacecase.ui.Tokens;
import com.hashimjacobs.spacecase.GameConfig;
import com.hashimjacobs.spacecase.GameVersion;
import com.hashimjacobs.spacecase.OnAndroid;
import com.hashimjacobs.spacecase.asset.Assets;
import com.hashimjacobs.spacecase.asset.MapArt;
import com.hashimjacobs.spacecase.asset.MusicCue;
import com.hashimjacobs.spacecase.asset.MusicTrack;
import com.hashimjacobs.spacecase.asset.SoundBank;
import com.hashimjacobs.spacecase.asset.SoundFx;
import com.hashimjacobs.spacecase.asset.Sprite;
import com.hashimjacobs.spacecase.engine.Gamepad;
import com.hashimjacobs.spacecase.engine.PadState;
import com.hashimjacobs.spacecase.engine.MenuRepeat;
import com.hashimjacobs.spacecase.engine.RoundResult;
import com.hashimjacobs.spacecase.garage.Loadout;
import com.hashimjacobs.spacecase.mode.Galaxy;
import com.hashimjacobs.spacecase.mode.GameMode;
import com.hashimjacobs.spacecase.mode.Level;
import com.hashimjacobs.spacecase.prefs.Account;
import com.hashimjacobs.spacecase.prefs.ControlAction;
import com.hashimjacobs.spacecase.prefs.PadAction;
import com.hashimjacobs.spacecase.prefs.PadButton;
import com.hashimjacobs.spacecase.prefs.Difficulty;
import com.hashimjacobs.spacecase.prefs.HighScores;
import com.hashimjacobs.spacecase.prefs.Pilots;
import com.hashimjacobs.spacecase.prefs.SaveGames;
import com.hashimjacobs.spacecase.prefs.Profile;
import com.hashimjacobs.spacecase.prefs.SaveSlot;
import com.hashimjacobs.spacecase.prefs.Settings;
import com.hashimjacobs.spacecase.net.Cloud;
import com.hashimjacobs.spacecase.net.RelayClient;
import com.hashimjacobs.spacecase.net.Replay;
import com.hashimjacobs.spacecase.net.Packet;
import com.hashimjacobs.spacecase.net.NetworkedGame;
import com.hashimjacobs.spacecase.net.LobbyModel;
import com.hashimjacobs.spacecase.net.LevelStart;
import com.hashimjacobs.spacecase.engine.GameLoop;
import com.hashimjacobs.spacecase.engine.NetSetup;
import com.hashimjacobs.spacecase.net.GroupBoardModel;
import com.hashimjacobs.spacecase.net.GroupFormModel;
import com.hashimjacobs.spacecase.net.GroupInfo;
import com.hashimjacobs.spacecase.net.GroupSpec;
import com.hashimjacobs.spacecase.net.NetworkedLevel;
import com.hashimjacobs.spacecase.update.Installation;
import com.hashimjacobs.spacecase.update.Transfer;
import com.hashimjacobs.spacecase.update.Updates;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.net.URI;
import java.io.IOException;

/**
 * Owns the window and swaps whole screens through it.
 *
 * This replaces the GameStateMachine / GameState / GameIntro / GameStartMenu / GamePlay / GameEnd
 * stubs, which declared a screen-flow abstraction that was never implemented or called.
 *
 * Every screen is laid out at a fixed 996x864 and then scaled to fit the window, so the arena keeps
 * its aspect ratio at any size and the simulation never has to know the window changed.
 */
public final class SceneRouter {

    private final Stage stage;
    private final Settings settings;
    private final SoundBank sounds;
    private final HighScores highScores;
    private final Pilots pilots;
    private final SaveGames saves = SaveGames.load();
    /**
     * Who this machine is to the board and the profile shelf.
     *
     * Made here rather than passed in, like {@link #saves}: nothing outside these screens has ever
     * needed it, and both of its values make themselves on first use.
     */
    private final Account account = Account.load();
    private final Random random = new Random();
    /** Newer releases: found at launch, shown on the title screen, installed from {@link #showUpdate}. */
    private final Updates updates = new Updates();
    /**
     * The download in flight and how far it has got. Here rather than on the update screen, which
     * is rebuilt every time it is shown: a player who goes Back mid-download and returns finds the
     * same download and its bar, not a button that would start a second one into the same file.
     */
    private CompletableFuture<Void> preparing;
    private Transfer transfer;
    /** Redraws the bar on whichever update screen is up. Only ever touched on the JavaFX thread. */
    private Runnable onTransfer = () -> { };
    /** The title screen as last built, so a check that lands while it is up can redraw it. */
    private Parent startMenuRoot;

    /** How many of a release's notes the update screen lists before pointing at the release page. */
    private static final int UPDATE_NOTES = 6;

    /** How many places the board shows. Ten is what fits under a title beside two more rows. */
    private static final int BOARD_ROWS = 10;

    /** Black surround; whatever is left over when the window is not exactly 996x864. */
    private final StackPane shell = new StackPane();
    /** Holds the current screen at its natural size; scaled as a whole to fit the shell. */
    private final Group stage2d = new Group();

    private GameScreen activeGame;
    private Gamepad gamepad;

    /**
     * The map's idle pulse, while a map is on screen.
     *
     * Stopped in {@link #show} rather than at each place that navigates away, so leaving the map by
     * any route -- Escape, launching a level, the Back row -- cannot leave a timer running against a
     * canvas that is no longer mounted.
     */
    /**
     * The one timer any screen may run, stopped centrally by {@link #show}.
     *
     * The system map pulses with it and the lobby polls the relay with it. One field rather than
     * one per screen because only one screen is ever up, and because a timer nobody stops is a
     * screen that keeps running after the player has left it.
     */
    private AnimationTimer screenPulse;

    /** The title intro runs once per launch. */
    private boolean titleIntroPlayed;

    /** The room being joined or waited in, or null when no lobby is open. */
    private RelayClient lobbyRelay;
    /** Frames spent waiting in a lobby, for pacing what a waiting pilot repeats. */
    private int lobbyFrames;
    private static final int JOIN_EVERY_FRAMES = 120;
    private CompletableFuture<RelayClient> lobbyJoin;

    /** The network side of a running game, or null for a local one. */
    private NetworkedGame networked;

    public SceneRouter(Stage stage, Settings settings, SoundBank sounds, HighScores highScores,
                       Pilots pilots) {
        this.stage = stage;
        this.settings = settings;
        this.sounds = sounds;
        this.highScores = highScores;
        this.pilots = pilots;

        shell.setStyle("-fx-background-color: black;");
        shell.setAlignment(Pos.CENTER);
        shell.getChildren().add(stage2d);

        com.hashimjacobs.spacecase.PlatformLifecycle.start(this::onBackground, this::onForeground);
    }

    /** Whether going to the background paused a level, which then stays paused on the way back. */
    private boolean pausedALevel;

    /**
     * The app has left the screen but its process has not stopped: an Android TV's Home button.
     * A level pauses exactly as if the player had paused it; anything else just goes quiet.
     */
    private void onBackground() {
        pausedALevel = activeGame != null && activeGame.pauseForBackground();
        if (!pausedALevel) {
            sounds.setPaused(true);
        }
        settings.save();
        // Everything else the game stores -- the level checkpoint, slots, scores, pilots -- flushes
        // as it is written, so this should find nothing to do. It is here because Android may kill
        // a backgrounded app without another word, and this is the last moment the game is sure of.
        try {
            java.util.prefs.Preferences.userRoot().flush();
        } catch (java.util.prefs.BackingStoreException | RuntimeException unwritable) {
            System.err.println("[save] could not flush on the way to the background: " + unwritable);
        }
        // Android destroys the drawing surface about a second from now, and a JavaFX draw against a
        // destroyed surface never returns: measured on a Shield, the app could not take its surface
        // back and was killed for not responding. JavaFX only draws what has changed, so the whole
        // screen is taken out of the scene and nothing in it can change. Timers keep ticking against
        // nodes that are no longer shown, which costs nothing and draws nothing.
        shell.getChildren().remove(stage2d);
    }

    private void onForeground() {
        if (!shell.getChildren().contains(stage2d)) {
            shell.getChildren().add(stage2d);
        }
        // A paused level waits on its pause menu for the player; its sound comes back with it.
        if (!pausedALevel) {
            sounds.setPaused(false);
        }
        pausedALevel = false;
    }

    /**
     * The title screen: a short list, Continue first, the pilot's ship turning beside it.
     *
     * Nine rows at most, down from eleven. The ones a player wants on every visit stay here; the
     * ones they want now and then -- loading, pilots, the board, help -- sit one press away under
     * Extras, which is the Hades/Celeste shape: a front page that says "play", not a site map.
     */
    public void showStartMenu() {
        stopActiveGame();
        sounds.playMusic(MusicCue.MENU);

        // Continue only exists once there is a run to continue, and is first so it takes the focus:
        // a returning player is one press from where they left off.
        List<MenuButton> rows = new ArrayList<>();
        Optional<SaveSlot> held = saves.checkpoint();
        held.ifPresent(save -> rows.add(new MenuButton("Continue", save.describe(),
                () -> startGame(save.mode(), save))));
        // A pilot who has never cleared a level gets the intro first; anyone else goes straight in.
        rows.add(new MenuButton("Play", () -> {
            if (saves.clearedCount(GameMode.SOLO, Galaxy.VERDANCE) == 0) {
                playCutscene(Cutscene.INTRO, () -> startGame(GameMode.SOLO));
            } else {
                startGame(GameMode.SOLO);
            }
        }));
        rows.add(new MenuButton("Universe Map", () -> showGalaxySelect(GameMode.SOLO)));
        if (campaignComplete(GameMode.SOLO)) {
            rows.add(new MenuButton("Endless Run", () -> startEndless(GameMode.SOLO)));
        }
        rows.add(new MenuButton("Multiplayer", this::showMultiplayerMenu));
        rows.add(new MenuButton("Extras", "Load game, pilots, story, soundtrack, help", this::showExtras));
        updates.known().ifPresent(offer -> rows.add(new MenuButton(offer.headline(), offer.detail(),
                () -> showUpdate(this::showStartMenu))));
        rows.add(new MenuButton("Settings", () -> showSettings(this::showStartMenu)));
        // The session mute the M key already flips in a run, where a player first wants it: the
        // moment the title theme starts. Everything, not the music alone -- there is one mute.
        MenuButton[] sound = new MenuButton[1];
        sound[0] = new MenuButton("Sound", () -> {
            sounds.toggleMute();
            sound[0].setValue(sounds.isMuted() ? "Muted" : "On");
        });
        sound[0].setValue(sounds.isMuted() ? "Muted" : "On");
        rows.add(sound[0]);
        rows.add(new MenuButton("Exit", this::exit));
        MenuPanel panel = new MenuPanel(rows.toArray(new MenuButton[0]));

        ImageView logo = new ImageView(Assets.image(Sprite.TITLE_LOGO));
        logo.setFitWidth(Sprite.TITLE_LOGO.width());    // decoded at twice its box, for sharpness
        logo.setPreserveRatio(true);
        logo.setSmooth(true);
        String pilot = pilots.name(1);
        TitleHero hero = new TitleHero(Loadout.decode(pilots.loadoutCode(pilot), 1));
        Text pilotLine = MenuScreen.caption(pilot.toUpperCase(java.util.Locale.ROOT), Tokens.SIZE_BUTTON, Tokens.BRAND);
        Text bestLine = MenuScreen.caption(String.format("Best solo run  %,d", highScores.best(GameMode.SOLO)),
                Tokens.SIZE_SMALL, Tokens.TEXT_FAINT);
        VBox heroColumn = new VBox(Tokens.GAP_XS, hero.canvas(), pilotLine, bestLine);
        heroColumn.setAlignment(Pos.CENTER);

        StackPane root = MenuScreen.title(logo, panel, heroColumn,
                MenuScreen.hints("\u2191\u2193", "move", "Enter", "select", "F11", "fullscreen"));
        MenuNavigator navigator = panel.navigator();

        // The intro plays once per launch, not on every return from a submenu, and the first key
        // finishes it rather than being lost to it. Reduced flash skips it and holds the ship still.
        Animation intro = null;
        if (!titleIntroPlayed && !settings.reducedFlash()) {
            titleIntroPlayed = true;
            FadeTransition fade = new FadeTransition(Duration.millis(600), logo);
            fade.setFromValue(0);
            fade.setToValue(1);
            TranslateTransition slide = new TranslateTransition(Duration.millis(450), panel);
            slide.setFromX(-Tokens.ROW_WIDTH);
            slide.setToX(0);
            slide.setInterpolator(Interpolator.EASE_OUT);
            intro = new ParallelTransition(fade, slide);
        }
        Animation playing = intro;
        Predicate<KeyCode> keys = code -> {
            if (playing != null && playing.getStatus() == Animation.Status.RUNNING) {
                playing.stop();
                logo.setOpacity(1);
                panel.setTranslateX(0);
                return true;
            }
            return navigator.handleKey(code);
        };
        show(root, keys);
        startMenuRoot = root;
        if (intro != null) {
            intro.play();
        }
        if (!settings.reducedFlash()) {
            AnimationTimer turn = new AnimationTimer() {
                @Override
                public void handle(long now) {
                    hero.tick();
                }
            };
            turn.start();
            screenPulse = turn;
        }
    }

    /** The occasional destinations the title screen no longer lists. Their Back returns here. */
    public void showExtras() {
        MenuPanel panel = new MenuPanel(
                new MenuButton("Load Game", this::showLoadMenu),
                new MenuButton("Pilots", this::showPilots),
                new MenuButton("Leaderboard", () -> showLeaderboard(GameMode.SOLO)),
                new MenuButton("Story", this::showStory),
                new MenuButton("Soundtrack", this::showSoundtrack),
                new MenuButton("Sound Effects", this::showSoundEffects),
                new MenuButton("Help", this::showHelp),
                new MenuButton("About", this::showAbout),
                new MenuButton("Back", this::showStartMenu));
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(this::showStartMenu);
        show(MenuScreen.build("EXTRAS", panel), navigator::handleKey);
    }

    /**
     * The cutscenes seen so far, replayable. Unseen ones are listed but locked, with what opens them.
     * Seen means cleared in either campaign, since a co-op run plays the same scenes.
     */
    public void showStory() {
        sounds.playMusic(MusicCue.MENU);
        List<MenuButton> rows = new ArrayList<>();
        for (Cutscene scene : Cutscene.values()) {
            Galaxy gate = scene.unlockedBy();
            boolean seen = gate == null || saves.clearedCount(GameMode.SOLO, gate) == Galaxy.LEVELS_PER_GALAXY
                    || saves.clearedCount(GameMode.COOP, gate) == Galaxy.LEVELS_PER_GALAXY;
            MenuButton row = new MenuButton(scene.title(),
                    seen ? scene.when() : "locked -- clear " + gate.label(),
                    () -> playCutscene(scene, this::showStory));
            row.setLocked(!seen);
            rows.add(row);
        }
        rows.add(new MenuButton("Back", this::showExtras));
        MenuPanel panel = new MenuPanel(rows.toArray(new MenuButton[0]));
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(this::showExtras);
        show(MenuScreen.build("STORY", panel), navigator::handleKey);
    }

    /** Plays a scene full screen, then runs {@code then}. */
    private void playCutscene(Cutscene scene, Runnable then) {
        // A scene is video and a mixed soundtrack, both through javafx.media. Where that module does
        // not exist -- the Android build -- there is nothing to show, so the story is skipped.
        if (!Platform.isSupported(ConditionalFeature.MEDIA)) {
            then.run();
            return;
        }
        Cutscene.Screen screen = scene.play(sounds, then);
        // A scene lays its film band out against the arena's width, so it keeps it.
        screen.root().setUserData(FIXED_WIDTH);
        show(screen.root(), screen.keys());
    }

    /** Every track, playable on demand. Leaving puts the menu theme back on. */
    public void showSoundtrack() {
        Runnable back = () -> {
            sounds.playMusic(MusicCue.MENU);
            showExtras();
        };
        List<MenuButton> rows = new ArrayList<>();
        // One line per row: MenuPanel's twelve visible rows are sized for one-line buttons, and a
        // "where it plays" second line ran the panel off the bottom of the stage.
        for (MusicTrack track : MusicTrack.values()) {
            rows.add(new MenuButton(titleCase(track.name()), () -> sounds.playTrack(track)));
        }
        rows.add(new MenuButton("Back", back));
        MenuPanel panel = new MenuPanel(rows.toArray(new MenuButton[0]));
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(back);
        show(MenuScreen.build("SOUNDTRACK", panel), navigator::handleKey);
    }

    /** Every effect, one press each, over whatever music is playing. */
    public void showSoundEffects() {
        List<MenuButton> rows = new ArrayList<>();
        for (SoundFx effect : SoundFx.values()) {
            rows.add(new MenuButton(titleCase(effect.name()), () -> sounds.play(effect)));
        }
        rows.add(new MenuButton("Back", this::showExtras));
        MenuPanel panel = new MenuPanel(rows.toArray(new MenuButton[0]));
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(this::showExtras);
        show(MenuScreen.build("SOUND EFFECTS", panel), navigator::handleKey);
    }

    /** {@code AEONS_END} to "Aeons End": enum names are the labels, so a new track needs no copy. */
    private static String titleCase(String constant) {
        StringBuilder out = new StringBuilder();
        for (String word : constant.split("_")) {
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(word.charAt(0)).append(word.substring(1).toLowerCase(java.util.Locale.ROOT));
        }
        return out.toString();
    }

    /**
     * Tier one of the map: which galaxy.
     *
     * A list, not a canvas. Five rows is what {@link MenuPanel} is for, and it brings keyboard,
     * gamepad, mouse, focus painting, the repeat gate and Escape with it. A spatial galaxy chooser
     * would be animation work with no navigational payoff.
     *
     * Locked galaxies are shown with the reason, which is the opposite of what the old level select
     * did -- it omitted anything unreached, so the campaign had no visible shape.
     */
    public void showGalaxySelect(GameMode mode) {
        List<MenuButton> rows = new ArrayList<>();
        for (Galaxy galaxy : Galaxy.values()) {
            boolean open = saves.isGalaxyUnlocked(mode, galaxy);
            int done = saves.clearedCount(mode, galaxy);
            String label = roman(galaxy.number()) + "   " + galaxy.label();
            String status;
            if (!open) {
                // Safe only because SaveGames.isGalaxyUnlocked returns true for ordinal zero
                // unconditionally, so the first galaxy never reaches this branch. That invariant
                // lives in another class; if it ever gains a condition, this reads values()[-1].
                Galaxy before = Galaxy.values()[galaxy.ordinal() - 1];
                status = "locked - clear " + before.label();
            } else if (done == Galaxy.LEVELS_PER_GALAXY) {
                status = "complete   " + saves.percent(galaxy) + "%";
            } else {
                status = done + "/" + Galaxy.LEVELS_PER_GALAXY + " cleared   " + saves.percent(galaxy) + "%";
            }
            MenuButton row = new MenuButton(label, () -> showSystemMap(mode, galaxy));
            row.setValue(status);
            row.setLocked(!open);
            rows.add(row);
        }
        // Offered here rather than on Settings because this is the screen that shows progress, and
        // because Settings is shared with the pause overlay -- mid-run is the last place to put an
        // erase. Hidden with nothing to erase: a first-time player has no use for it.
        if (saves.clearedMask(mode) != 0) {
            rows.add(new MenuButton("Reset progress", () -> showResetConfirm(mode)));
        }
        rows.add(new MenuButton("Back", this::showStartMenu));

        MenuPanel panel = new MenuPanel(rows.toArray(new MenuButton[0]));
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(this::showStartMenu);

        GalaxyPreview preview = new GalaxyPreview();
        HBox body = new HBox(Tokens.GAP_L, panel, preview.canvas());
        body.setAlignment(Pos.CENTER);
        StackPane root = MenuScreen.build("UNIVERSE", body,
                MenuScreen.caption("Campaign " + saves.percent(null) + "% complete. Finish a galaxy to open the next one; "
                        + "each level's challenges are on its map.", 12, Tokens.TEXT_FAINT));
        // The focused galaxy's planet beside the list and its sky behind it. Reset and Back keep
        // whichever galaxy was last focused rather than blanking the screen.
        navigator.alsoOnFocusMoved(focused -> {
            if (focused < Galaxy.values().length) {
                Galaxy galaxy = Galaxy.values()[focused];
                MapArt art = MapArt.valueOf(galaxy.name());
                preview.show(art, saves.isGalaxyUnlocked(mode, galaxy));
                root.setBackground(MenuScreen.backdrop(Assets.mapSky(art)));
            }
        });
        show(root, navigator::handleKey);

        if (!settings.reducedFlash()) {
            AnimationTimer turn = new AnimationTimer() {
                @Override
                public void handle(long now) {
                    preview.tick();
                }
            };
            turn.start();
            screenPulse = turn;
        }
    }

    /**
     * Asks before erasing, with keeping the run focused first.
     *
     * A screen rather than a JavaFX dialog: the game is driven by a pad as much as a keyboard, and
     * MenuPanel already brings pad, mouse, focus painting and Escape with it. Cancel sits in row
     * one because MenuPanel focuses row one, so the fast reflex -- Enter, then Enter again -- keeps
     * the campaign rather than destroying it.
     */
    private void showResetConfirm(GameMode mode) {
        MenuPanel panel = new MenuPanel(
                new MenuButton("No, keep my progress", () -> showGalaxySelect(mode)),
                new MenuButton("Yes, erase every galaxy", () -> {
                    saves.resetProgress();
                    showGalaxySelect(mode);
                }));
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(() -> showGalaxySelect(mode));

        StackPane root = MenuScreen.build("RESET PROGRESS", panel,
                MenuScreen.caption("Every galaxy goes back to locked, and the saved runs go with "
                        + "it. This cannot be undone.", 12, Tokens.TEXT_FAINT),
                MenuScreen.caption("High scores and your pilots are kept.", 11, Tokens.TEXT_GHOST));
        show(root, navigator::handleKey);
    }

    /**
     * Tier two: a galaxy's ten levels as a route.
     *
     * The canvas repaints on demand rather than on a timer, except for the one idle pulse on the
     * next-up node -- and that timer is not started at all when reduced flash is set, so the screen
     * is entirely still for a player who asked for stillness.
     */
    public void showSystemMap(GameMode mode, Galaxy galaxy) {
        SystemMapModel map = new SystemMapModel(mode, galaxy, saves, highScores);
        // The first pilot's ship, as the garage last left it.
        Loadout loadout = Loadout.decode(pilots.loadoutCode(pilots.name(1)), 1);
        SystemMapView view = new SystemMapView(map, settings, loadout);

        map.setOnBack(() -> showGalaxySelect(mode));
        map.setOnLaunch(level -> startGame(mode, SaveSlot.forReplay(mode, level)));
        map.setOnChanged(view::draw);

        StackPane root = MenuScreen.build(galaxy.label().toUpperCase(java.util.Locale.ROOT),
                view.canvas());
        root.setBackground(MenuScreen.backdrop(Assets.mapSky(MapArt.valueOf(galaxy.name()))));
        view.draw();
        show(root, map::handleKey);

        if (!settings.reducedFlash()) {
            AnimationTimer pulse = new AnimationTimer() {
                @Override
                public void handle(long now) {
                    view.tick();
                    view.draw();
                }
            };
            pulse.start();
            screenPulse = pulse;
        }
    }

    /** I, II, III ... for the galaxy rows. Five of them, so a table beats an algorithm. */
    private static String roman(int number) {
        String[] numerals = {"I", "II", "III", "IV", "V"};
        return number >= 1 && number <= numerals.length ? numerals[number - 1] : String.valueOf(number);
    }

    /** Whether every galaxy is finished, which is what unlocks the endless run. */
    private boolean campaignComplete(GameMode mode) {
        for (Galaxy galaxy : Galaxy.values()) {
            if (saves.clearedCount(mode, galaxy) < Galaxy.LEVELS_PER_GALAXY) {
                return false;
            }
        }
        return true;
    }

    /** The three manual slots, labelled by what is in them. */
    public void showLoadMenu() {
        List<MenuButton> rows = new ArrayList<>();
        for (int number = 1; number <= SaveGames.SLOTS; number++) {
            Optional<SaveSlot> held = saves.slot(number);
            String detail = held.map(SaveSlot::describe).orElse("empty");
            // An empty slot does nothing when chosen, which is the right amount of feedback for
            // a row that says "empty".
            Runnable action = held.<Runnable>map(save -> () -> startGame(save.mode(), save))
                    .orElse(() -> {
                    });
            rows.add(new MenuButton("Slot " + number, detail, action));
        }
        // Here rather than on the main menu because this is the screen a player is already on when
        // they are thinking about where their runs live.
        rows.add(new MenuButton("Cloud Save", "carry this profile to another machine",
                this::showCloudSave));
        rows.add(new MenuButton("Back", this::showExtras));

        MenuPanel panel = new MenuPanel(rows.toArray(new MenuButton[0]));
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(this::showExtras);

        StackPane root = MenuScreen.build("LOAD GAME", panel,
                MenuScreen.caption("Save to a slot from the pause menu during a run", 12,
                        Tokens.TEXT_FAINT));
        show(root, navigator::handleKey);
    }

    public void showPilots() {
        NameEntryPanel panel = new NameEntryPanel(pilots, this::showExtras);
        StackPane root = MenuScreen.build("PILOTS",
                panel,
                MenuScreen.caption("Names show under your ship. Rank is earned across every run.", 12,
                        Tokens.TEXT_FAINT));
        // The keyboard mounts into the root rather than into the panel, so it covers the title and
        // the caption too and the column underneath never re-lays out. Same for the two screens
        // below, which are the other places a code gets entered.
        panel.setOverlayHost(root);
        show(root, panel::handleKey);
    }

    /**
     * The board, best first, for one mode.
     *
     * Built empty and filled in when the answer arrives, rather than held on the previous screen
     * while a server is asked. The rows never change shape, only their text -- the same reason
     * {@code LobbyPanel} rewrites rows instead of rebuilding itself, and here it also means a slow
     * board cannot move the cursor out from under somebody who has already pressed down.
     */
    public void showLeaderboard(GameMode mode) {
        GameMode other = mode == GameMode.SOLO ? GameMode.COOP : GameMode.SOLO;
        URI base = RelayClient.defaultBase();
        showBoard(mode.label().toUpperCase() + " BOARD",
                "Every run you finish is posted under your pilot's name.",
                () -> Cloud.top(base, mode),
                // Solo to Co-op to Helpers and round again: one row, so the ten places and the
                // way out still fit the panel without scrolling.
                mode == GameMode.SOLO
                        ? new MenuButton(other.label() + " board", () -> showLeaderboard(other))
                        : new MenuButton("Helpers board", this::showHelperBoard));
    }

    /**
     * The pilots who have cleared the most levels in other pilots' groups.
     *
     * A row is added by the relay itself when a group's host reports a level won, for everyone
     * else flying in it -- so, unlike a score, it is not something a pilot posts about themselves.
     */
    public void showHelperBoard() {
        URI base = RelayClient.defaultBase();
        String name = pilots.name(1);
        showBoard("HELPERS BOARD",
                "Levels cleared in other pilots' groups. " + name + " has "
                        + String.format("%,d", pilots.helpPoints(name)) + " help points.",
                () -> Cloud.helpers(base),
                new MenuButton(GameMode.SOLO.label() + " board", () -> showLeaderboard(GameMode.SOLO)));
    }

    /**
     * Ten places, a way to the next board and a way out.
     *
     * The rows are built at once and filled when the relay answers, so nothing on the screen moves
     * when it does.
     */
    private void showBoard(String title, String caption, java.util.function.Supplier<List<Cloud.Entry>> fetch,
                           MenuButton next) {
        MenuButton[] entries = new MenuButton[BOARD_ROWS];
        for (int at = 0; at < entries.length; at++) {
            entries[at] = new MenuButton("", () -> { });
            entries[at].setRow(String.valueOf(at + 1), at == 0 ? "loading..." : "");
            entries[at].setLocked(true);
        }
        MenuButton[] rows = new MenuButton[entries.length + 2];
        System.arraycopy(entries, 0, rows, 0, entries.length);
        rows[rows.length - 2] = next;
        rows[rows.length - 1] = new MenuButton("Back", this::showExtras);

        MenuPanel panel = new MenuPanel(rows);
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(this::showExtras);
        // The cursor starts on the first thing worth pressing rather than on row one, which here is
        // a score nobody can do anything with.
        navigator.focus(entries.length);

        StackPane root = MenuScreen.build(title, panel,
                MenuScreen.caption(caption, 12, Tokens.TEXT_FAINT));
        show(root, navigator::handleKey);

        CompletableFuture.supplyAsync(fetch)
                .thenAccept(board -> Platform.runLater(() -> fillBoard(entries, board)));
    }

    /**
     * Writes a fetched board into the rows that are already on screen.
     *
     * Guarded on the rows still being mounted, because a board takes as long as it takes and the
     * player may well have left: {@code getScene()} going null is how a node says it is no longer
     * anybody\'s business.
     */
    private void fillBoard(MenuButton[] entries, List<Cloud.Entry> board) {
        if (entries.length == 0 || entries[0].getScene() == null) {
            return;
        }
        for (int at = 0; at < entries.length; at++) {
            Cloud.Entry entry = at < board.size() ? board.get(at) : null;
            // A dash is a place nobody holds yet, which only reads that way next to places someone
            // does. On a board with nothing on it at all, nine of them read as a broken screen, so
            // the first row says so plainly and the rest say nothing.
            // A tick for a run the relay replayed and agreed with; nothing for one it has not yet;
            // a cross for one it could not reproduce.
            String mark = entry == null ? "" : entry.verified() > 0 ? "  \u2713" : entry.verified() < 0 ? "  \u2717" : "";
            // The preset the score was set on, so a Normal run is never read as a Suffer one. Blank
            // for rows posted before the board kept it.
            String preset = entry == null ? "" : Difficulty.labelOf(entry.difficulty());
            String value = entry != null
                    ? entry.name() + "   " + String.format("%,d", entry.score()) + mark
                            + (preset.isEmpty() ? "" : "   \u00b7   " + preset)
                    : board.isEmpty() ? "" : "-";
            entries[at].setRow(String.valueOf(at + 1), value);
        }
        if (board.isEmpty()) {
            entries[0].setRow("1", "nothing posted yet");
        }
    }

    /** Carrying a profile between machines. The panel does the talking; this screen only hosts it. */
    public void showCloudSave() {
        CloudPanel panel = new CloudPanel(account, this::showRestoreConfirm, this::showLoadMenu);
        StackPane root = MenuScreen.build("CLOUD SAVE", panel,
                MenuScreen.caption("Upload here, then type this code on your other machine.", 12,
                        Tokens.TEXT_FAINT),
                MenuScreen.caption("Anyone with the code has the profile. Read it to nobody else.",
                        11, Tokens.TEXT_GHOST));
        panel.setOverlayHost(root);
        show(root, panel::handleKey);
    }

    /**
     * Asks before a downloaded profile replaces this machine\'s.
     *
     * The same shape as {@link #showResetConfirm}, and for the same reason: this erases runs that
     * cannot be got back, and the cautious row is row one because {@code MenuPanel} focuses row one
     * -- so the reflex of pressing Enter twice keeps the campaign rather than losing it.
     */
    private void showRestoreConfirm(String profile) {
        MenuPanel panel = new MenuPanel(
                new MenuButton("No, keep this machine\'s progress", this::showCloudSave),
                new MenuButton("Yes, replace it with the download", () -> {
                    boolean written = Profile.restore(profile);
                    showLoadMenu();
                    if (!written) {
                        // Nothing was touched -- restore parses before it clears -- so there is
                        // nothing to undo and nothing to say beyond that it did not happen.
                        showCloudSave();
                    }
                }));
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(this::showCloudSave);

        StackPane root = MenuScreen.build("REPLACE PROGRESS", panel,
                MenuScreen.caption("The downloaded profile replaces this machine\'s runs, pilots "
                        + "and high scores. This cannot be undone.", 12, Tokens.TEXT_FAINT),
                MenuScreen.caption("Settings and controls stay as they are on this machine.", 11,
                        Tokens.TEXT_GHOST));
        show(root, navigator::handleKey);
    }

    public void showMultiplayerMenu() {
        MenuButton coop = new MenuButton("Co-op", "survive together", () -> startGame(GameMode.COOP));
        // Co-op keeps its own cleared-levels record, so it gets its own way into the map rather
        // than inheriting whichever galaxy the solo campaign happens to be in.
        MenuButton coopMap = new MenuButton("Co-op Campaign", () -> showGalaxySelect(GameMode.COOP));
        MenuButton battle = new MenuButton("Battle", "face each other", () -> startGame(GameMode.BATTLE));
        MenuButton online = new MenuButton("Online Groups", "help a pilot, or ask for help",
                this::showGroupBoard);
        MenuButton back = new MenuButton("Back", this::showStartMenu);
        MenuPanel panel = new MenuPanel(coop, coopMap, battle, online, back);

        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(this::showStartMenu);

        StackPane root = MenuScreen.build("MULTIPLAYER",
                panel,
                // It said "two players, one keyboard" until the two rows above it existed.
                MenuScreen.caption("One keyboard, or up to four over the wire", 12, Tokens.TEXT_FAINT));
        show(root, navigator::handleKey);
    }

    /**
     * The game board: every public group open right now, to browse, filter and join.
     *
     * Asks the relay again every few seconds while it is up, off the FX thread, from the one timer
     * a screen is allowed. A listing is a minute stale at worst, which is fine for a list of
     * people waiting for company -- and a row that filled in the meantime fails the ordinary way
     * a full room always has.
     */
    public void showGroupBoard() {
        showGroupBoard(null);
    }

    /** @param notice why the pilot is back here, when it was not their choice; null otherwise */
    private void showGroupBoard(String notice) {
        stopActiveGame();
        closeLobby();
        GroupBoardModel model = new GroupBoardModel();
        GroupBoardPanel panel = new GroupBoardPanel(model,
                listing -> showLobby(null, listing.code()),
                this::showCreateGroup,
                () -> showLobby(null, null),
                this::showMultiplayerMenu);

        StackPane root = notice == null
                ? MenuScreen.build("ONLINE GROUPS", panel)
                : MenuScreen.build("ONLINE GROUPS",
                        MenuScreen.caption(notice, Tokens.SIZE_LABEL, Tokens.TEXT_MUTED), panel);
        if (notice != null) {
            sounds.playMusic(MusicCue.MENU);
        }
        show(root, panel.navigator()::handleKey);

        URI base = RelayClient.defaultBase();
        AnimationTimer poll = new AnimationTimer() {
            @Override
            public void handle(long now) {
                if (!model.refreshDue(now)) {
                    return;
                }
                model.asked(now);
                String galaxy = model.galaxyQuery();
                String difficulty = model.difficultyQuery();
                CompletableFuture.supplyAsync(() -> Cloud.groups(base, galaxy, difficulty))
                        .thenAccept(found -> Platform.runLater(() -> {
                            found.ifPresentOrElse(model::loaded, model::failed);
                            // The pilot may have left while the relay was thinking.
                            if (panel.getScene() != null) {
                                panel.refresh();
                            }
                        }));
            }
        };
        poll.start();
        screenPulse = poll;
    }

    /** Opening a group of one's own: public or private, how many, and what to fly. */
    public void showCreateGroup() {
        GroupFormModel model = new GroupFormModel(
                galaxy -> saves.isGalaxyUnlocked(GameMode.COOP, galaxy),
                level -> saves.isUnlocked(GameMode.COOP, level),
                settings.difficulty());
        GroupFormPanel panel = new GroupFormPanel(model,
                spec -> showLobby(spec, null), this::showGroupBoard);
        StackPane root = MenuScreen.build("CREATE GROUP", panel);
        show(root, panel.navigator()::handleKey);
    }

    /**
     * The room: opening a socket, watching who arrives, and beginning when the host says so.
     *
     * The one screen in the game that waits on something outside the machine. Nothing in
     * {@code scene} has ever done that, and the shape here is deliberately the one the engine
     * already uses for slow work: {@link RelayClient#join} blocks for up to ten seconds, so it runs
     * on a background thread, and a timer polls -- the same bargain {@code Assets.warmedUp()} and
     * {@code GameLoop.stepWarp} make. A callback firing on the socket's thread would be touching
     * scene graph nodes from the wrong one.
     *
     * @param create the group to open and host, or null to join somebody else's
     * @param code   the room to join, from the board; null with {@code create} null means the
     *               pilot types a code somebody read out
     */
    public void showLobby(GroupSpec create, String code) {
        closeLobby();
        LobbyModel model = new LobbyModel();
        LobbyPanel panel = new LobbyPanel(model, () -> lobbyAction(model), this::showGroupBoard);

        boolean typing = create == null && code == null;
        StackPane root = MenuScreen.build(create != null ? "YOUR GROUP" : "JOIN GROUP", panel,
                MenuScreen.caption(create != null
                        ? "start whenever you like; help can arrive at the start of any level"
                        : typing ? "choose the code row and enter theirs"
                        : "leave whenever you like", 12, Tokens.TEXT_FAINT));
        panel.setOverlayHost(root);
        show(root, panel::handleKey);

        if (!typing) {
            connectToRelay(model, create, code);
        }
        AnimationTimer poll = new AnimationTimer() {
            @Override
            public void handle(long now) {
                pollLobby(model, panel);
            }
        };
        poll.start();
        screenPulse = poll;
    }

    /** The action row: join the typed room, or -- once the host is ready -- start the fight. */
    private void lobbyAction(LobbyModel model) {
        if (model.state() == LobbyModel.State.CHOOSING && model.codeIsComplete()) {
            connectToRelay(model, null, model.typed());
            return;
        }
        if (model.canStart() && lobbyRelay != null) {
            // Only the host reaches here, and it begins its own game rather than waiting for its
            // own packet: the relay forwards to everyone else, never back to the sender.
            // A group flies what its host asked for help with. A bare room, which only an older
            // game can still open, flies the campaign from its first level on the host's preset.
            GroupInfo group = model.group();
            Level level = group == null ? Level.values()[0] : group.level();
            Difficulty difficulty = group == null ? settings.difficulty() : group.difficulty();
            LevelStart opening = new LevelStart(new Random().nextLong(), 0, difficulty,
                    SaveSlot.forReplay(GameMode.COOP, level),
                    model.peers(), model.loadoutsInSeatOrder());
            lobbyRelay.send(Packet.start(model.localSlot(), opening).encode());
            model.starting();
            beginNetworkedGame(model, opening);
        }
    }

    /** Opens the socket off the FX thread. A ten-second block here would be a frozen window. */
    private void connectToRelay(LobbyModel model, GroupSpec create, String room) {
        model.connecting();
        URI base = RelayClient.defaultBase();
        // Read here, on the FX thread, rather than inside the task.
        String name = pilots.name(1);
        String player = account.id();
        lobbyJoin = CompletableFuture.supplyAsync(() -> {
            try {
                String code = create == null ? room : Cloud.createGroup(base, create, name);
                return RelayClient.join(base, code, name, player);
            } catch (IOException | InterruptedException refused) {
                throw new CompletionException(refused);
            }
        });
    }

    /**
     * One frame of lobby: has the socket opened, who is here, and has the host spoken.
     *
     * Everything the relay says arrives through {@code drainTo} on this thread, which is the whole
     * of {@link RelayClient}'s threading contract. Draining here is safe because no intent can be
     * in flight yet -- the lockstep that would want them is not built until the terms arrive.
     */
    private void pollLobby(LobbyModel model, LobbyPanel panel) {
        if (lobbyJoin != null && lobbyJoin.isDone()) {
            try {
                lobbyRelay = lobbyJoin.join();
                RelayClient.Welcome welcome = lobbyRelay.welcome();
                model.group(lobbyRelay.group().orElse(null));
                model.joined(welcome.room(), welcome.slot(), welcome.peers(), lobbyRelay.isHost());
                model.loadout(welcome.slot(), localLoadoutCode());
                // Announced immediately, so the host can start the moment the room is full rather
                // than waiting for a round of introductions.
                lobbyRelay.send(Packet.ready(welcome.slot(), 0, localLoadoutCode()).encode());
            } catch (CompletionException | CancellationException refused) {
                model.failed(reasonFor(refused));
            }
            lobbyJoin = null;
        }

        if (lobbyRelay != null && model.state() == LobbyModel.State.WAITING) {
            if (lobbyRelay.closed()) {
                // The group was its host's, and they have gone.
                closeLobby();
                model.failed("the host closed the group");
                panel.refresh();
                return;
            }
            model.roster(lobbyRelay.peers());
            model.names(lobbyRelay.names());
            model.group(lobbyRelay.group().orElse(null));
            // A fight is already under way: ask to be flown from the next level. Asked again
            // every couple of seconds, because the host forgets every request at each barrier.
            if (model.inFlight() && lobbyFrames++ % JOIN_EVERY_FRAMES == 0) {
                lobbyRelay.send(Packet.join(model.localSlot(), localLoadoutCode()).encode());
            }
            lobbyRelay.drainTo(bytes -> acceptInLobby(model, bytes));
        }
        panel.refresh();
    }

    private void acceptInLobby(LobbyModel model, byte[] bytes) {
        if (lobbyRelay == null && networked != null) {
            // The terms arrived earlier in this same read of the socket and the game has begun.
            // What follows them is that game's first input, and dropping it would stall the
            // match on ticks nobody will send twice.
            networked.receive(bytes);
            return;
        }
        Packet packet;
        try {
            packet = Packet.decode(bytes);
        } catch (IllegalArgumentException malformed) {
            return;
        }
        switch (packet.kind()) {
            case READY -> model.loadout(packet.playerNumber(), packet.text());
            // Only terms that name this pilot are theirs to fly. A start for a fight they are
            // not part of is the room carrying on without them, and they keep waiting.
            case START -> LevelStart.decode(packet.text())
                    .filter(opening -> opening.seats().contains(model.localSlot()))
                    .ifPresent(opening -> {
                        model.starting();
                        beginNetworkedGame(model, opening);
                    });
            default -> {
            }
        }
    }

    /** Turns a failed join into something a player can act on rather than a stack trace. */
    private static String reasonFor(Throwable refused) {
        Throwable cause = refused.getCause() == null ? refused : refused.getCause();
        String message = cause.getMessage();
        if (message != null && message.contains("409")) {
            return "that room is full";
        }
        return message == null ? "the relay did not answer" : message;
    }

    /** This machine's pilot is always seat one locally, whatever seat they hold in the room. */
    private String localLoadoutCode() {
        return pilots.loadoutCode(pilots.name(1));
    }

    public void showSettings(Runnable onBack) {
        SettingsPanel panel = new SettingsPanel(settings, sounds, this::padStatus, onBack,
                () -> showControls(() -> showSettings(onBack)),
                () -> showControllers(() -> showSettings(onBack)));
        StackPane root = MenuScreen.build("SETTINGS", panel);
        show(root, panel::handleKey);
    }

    /**
     * Rebinding the keyboard.
     *
     * A screen of its own rather than ten more rows on Settings, which is already the longest menu
     * in the game. The capture handler runs ahead of the navigator so a key being bound is not also
     * read as a menu move.
     */
    public void showControls(Runnable onBack) {
        ControlsPanel panel = new ControlsPanel(settings, onBack);
        MenuNavigator navigator = panel.navigator(onBack);
        StackPane root = MenuScreen.build("KEYBOARD", panel,
                MenuScreen.caption("Choose a row, then press the key you want. "
                        + "Escape backs out.", 12, Tokens.TEXT_FAINT));
        show(root, code -> panel.captureKey(code) || navigator.handleKey(code));
    }

    /**
     * Binding a gamepad, on a drawing of it.
     *
     * The pulse is what lights the drawing as buttons go down; {@link #show} stops it with the
     * screen, as it does the turning planet on the galaxy list.
     */
    public void showControllers(Runnable onBack) {
        ControllerPanel panel = new ControllerPanel(settings, gamepad, onBack);
        MenuNavigator navigator = panel.navigator(onBack);
        StackPane root = MenuScreen.build("CONTROLLER", panel,
                MenuScreen.caption("Choose an action, then hold the button you want for a second, "
                        + "or click it on the drawing. The stick and d-pad always move.",
                        12, Tokens.TEXT_FAINT));
        show(root, code -> panel.captureKey(code) || navigator.handleKey(code));
        AnimationTimer live = new AnimationTimer() {
            @Override
            public void handle(long now) {
                panel.tick(now);
            }
        };
        live.start();
        screenPulse = live;
    }

    /** Read off the bindings rather than written out, so the page cannot go stale after a rebind. */
    private String movementKeys(int player) {
        return settings.key(player, ControlAction.UP).getName()
                + "  " + settings.key(player, ControlAction.LEFT).getName()
                + "  " + settings.key(player, ControlAction.DOWN).getName()
                + "  " + settings.key(player, ControlAction.RIGHT).getName();
    }

    private String padButton(PadAction action) {
        return settings.padButton(1, action).label();
    }

    private String fireKey(int player) {
        return settings.key(player, ControlAction.FIRE).getName();
    }

    /** What the game is and where it came from. */
    public void showAbout() {
        VBox lines = new VBox(7);
        lines.setAlignment(Pos.CENTER_LEFT);
        lines.getChildren().add(MenuScreen.caption("SPACE CASE", Tokens.SIZE_HEADING, Color.WHITE));
        lines.getChildren().add(MenuScreen.caption(
                "Version " + GameVersion.current()
                        + (GameVersion.date().isEmpty() ? "" : "   \u00b7   " + GameVersion.date()),
                Tokens.SIZE_BODY, Tokens.BRAND));
        List<String> rows = List.of(
                "",
                "A space shooter across five galaxies and fifty levels: fly top-down",
                "and side-on, fight a flagship at the end of every level, fit out your",
                "ship in the garage, and play solo, co-op or head to head.",
                "",
                "HISTORY",
                "Hashim Jacobs built Space Case as redemption for a shitty game he",
                "submitted for an assignment during his undergrad at San Francisco",
                "State University. What began in 2017 as an infinite vertical-scrolling",
                "Space Invaders spin-off kept evolving, little by little.",
                "",
                "The original game was built by hand, before AI tools existed. Newer",
                "music, voices and cutscenes were made with AI and are credited in",
                "ASSETS.md.");
        for (String row : rows) {
            boolean heading = row.equals("HISTORY");
            lines.getChildren().add(MenuScreen.caption(row, heading ? Tokens.SIZE_SMALL : Tokens.SIZE_BODY,
                    heading ? Tokens.LABEL : Tokens.TEXT_MUTED));
        }

        MenuButton check = new MenuButton("Check for updates", () -> showUpdate(this::showAbout));
        MenuButton back = new MenuButton("Back", this::showExtras);
        MenuPanel panel = new MenuPanel(check, back);
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(this::showExtras);
        navigator.focus(1);

        show(MenuScreen.build("ABOUT", lines, panel), navigator::handleKey);
    }

    /**
     * The quiet check at launch, if the player has not turned it off: off the JavaFX thread, and
     * silent whatever happens -- no network is not worth a word on the title screen. A newer release
     * appears as a row there; if the title screen is still up when the answer lands, it is redrawn
     * with that row.
     */
    public void checkForUpdatesAtLaunch() {
        boolean ask = settings.checkForUpdates();
        Thread check = new Thread(() -> {
            updates.cleanUp();
            if (!ask) {
                return;
            }
            try {
                if (updates.check().isPresent()) {
                    Platform.runLater(() -> {
                        if (startMenuRoot != null && stage2d.getChildren().contains(startMenuRoot)) {
                            showStartMenu();
                        }
                    });
                }
            } catch (IOException | RuntimeException quiet) {
                System.err.println("[update] launch check: " + quiet.getMessage());
            }
        }, "update-check");
        check.setDaemon(true);
        check.start();
    }

    /**
     * Checking for, downloading and installing a newer release.
     *
     * One action row whose label is the next step -- Check again, Download, Install and restart --
     * and a status above it, with what is new in the release and, while it downloads, a bar. The
     * slow steps run off the JavaFX thread and report back only while this screen is still mounted;
     * a download left running when the player goes Back carries on, and coming back finds it either
     * still filling its bar or ready to install.
     */
    public void showUpdate(Runnable onBack) {
        Installation installation = updates.installation();
        boolean source = installation.kind() == Installation.Kind.SOURCE;
        boolean android = installation.kind() == Installation.Kind.ANDROID;

        Text status = MenuScreen.caption("", Tokens.SIZE_HEADING, Color.WHITE);
        Text detail = MenuScreen.caption("", Tokens.SIZE_BODY, Tokens.TEXT_MUTED);
        detail.setWrappingWidth(Tokens.ROW_WIDTH + 160);
        status.setWrappingWidth(Tokens.ROW_WIDTH + 160);
        VBox notes = new VBox(4);
        DownloadBar bar = new DownloadBar();
        Text arrived = MenuScreen.caption("", Tokens.SIZE_SMALL, Tokens.TEXT_MUTED);
        VBox progress = new VBox(6, bar, arrived);
        VBox lines = new VBox(7,
                MenuScreen.caption("This copy is version " + GameVersion.current()
                        + (source ? ", run from a git checkout" : ""), Tokens.SIZE_BODY, Tokens.BRAND),
                status, detail, notes, progress);
        lines.setAlignment(Pos.CENTER_LEFT);
        // Unmanaged as well as invisible, so an absent block leaves no gap in the column.
        java.util.function.BiConsumer<Node, Boolean> present = (node, shown) -> {
            node.setVisible(shown);
            node.setManaged(shown);
        };
        present.accept(notes, false);
        present.accept(progress, false);
        java.util.function.Consumer<Updates.Offer> whatsNew = offer -> {
            notes.getChildren().clear();
            List<String> all = offer.notes();
            present.accept(notes, !all.isEmpty());
            if (all.isEmpty()) {
                return;
            }
            notes.getChildren().add(MenuScreen.caption("WHAT'S NEW", Tokens.SIZE_SMALL, Tokens.LABEL));
            for (String note : all.subList(0, Math.min(UPDATE_NOTES, all.size()))) {
                Text line = MenuScreen.caption("\u00b7  " + note, Tokens.SIZE_BODY, Tokens.TEXT_MUTED);
                line.setWrappingWidth(Tokens.ROW_WIDTH + 160);
                notes.getChildren().add(line);
            }
            if (all.size() > UPDATE_NOTES) {
                notes.getChildren().add(MenuScreen.caption(
                        "and " + (all.size() - UPDATE_NOTES) + " more at " + Updates.RELEASE_PAGE,
                        Tokens.SIZE_BODY, Tokens.TEXT_MUTED));
            }
        };

        Runnable[] onPress = {() -> { }};
        MenuButton action = new MenuButton("", () -> onPress[0].run());
        MenuButton back = new MenuButton("Back", onBack);
        MenuPanel panel = new MenuPanel(action, back);
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(onBack);
        StackPane root = MenuScreen.build("UPDATE", lines, panel);
        show(root, navigator::handleKey);

        // Each step sets the screen up for the next. An array so the steps can name each other.
        Runnable[] step = new Runnable[4];
        java.util.function.BiConsumer<String, Runnable> next = (label, then) -> {
            action.setText(label);
            action.setLocked(then == null);
            onPress[0] = then == null ? () -> { } : then;
        };
        java.util.function.Consumer<Throwable> failed = error -> {
            Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            status.setText("Could not update");
            present.accept(notes, false);
            present.accept(progress, false);
            String why = cause.getMessage() == null ? cause.toString() : cause.getMessage();
            detail.setText(why.isEmpty() ? why : Character.toUpperCase(why.charAt(0)) + why.substring(1)
                    + (why.endsWith(".") ? "" : "."));
            next.accept("Try again", step[0]);
        };
        Predicate<Void> mounted = unused -> root.getScene() != null;

        // 0: check.
        step[0] = () -> {
            status.setText("Checking...");
            present.accept(notes, false);
            present.accept(progress, false);
            detail.setText(source ? "Fetching from the branch this checkout tracks." : "Asking for the newest release.");
            next.accept("Checking...", null);
            CompletableFuture.supplyAsync(() -> {
                try {
                    return updates.check();
                } catch (IOException e) {
                    throw new CompletionException(e);
                }
            }).whenComplete((offer, error) -> Platform.runLater(() -> {
                if (!mounted.test(null)) {
                    return;
                }
                if (error != null) {
                    failed.accept(error);
                } else if (offer.isEmpty()) {
                    status.setText("You have the newest version");
                    detail.setText("");
                    next.accept("Check again", step[0]);
                } else {
                    step[1].run();
                }
            }));
        };
        // 1: an offer is known; show it, and download (or pull) on the press.
        step[1] = () -> {
            Updates.Offer offer = updates.known().orElseThrow();
            status.setText(offer.headline());
            whatsNew.accept(offer);
            if (!offer.installable()) {
                detail.setText(offer.whyNot());
                next.accept("Check again", step[0]);
                return;
            }
            if (offer.prepared()) {
                step[2].run();
                return;
            }
            // Puts this screen in front of the download: its bar, and what to do when it ends.
            Runnable watch = () -> {
                next.accept(source ? "Pulling..." : "Downloading...", null);
                Transfer watched = transfer;
                onTransfer = () -> {
                    bar.show(watched.fraction());
                    arrived.setText(watched.summary());
                };
                // A pull has no size to show and is over in seconds; the button's label is enough.
                present.accept(progress, !source);
                onTransfer.run();
                preparing.whenComplete((done, error) -> Platform.runLater(() -> {
                    if (!mounted.test(null)) {
                        return;
                    }
                    present.accept(progress, false);
                    if (error != null) {
                        failed.accept(error);
                    } else {
                        step[2].run();
                    }
                }));
            };
            detail.setText(source
                    ? offer.detail() + "\nThe game pulls them with git, then rebuilds and restarts."
                    : android
                            ? offer.detail() + ". The first time, Android asks you to allow installs from Space Case."
                            : offer.detail() + ".");
            if (preparing != null && !preparing.isDone()) {
                watch.run();
                return;
            }
            next.accept(source ? "Pull the changes" : "Download", () -> {
                Transfer started = new Transfer();
                transfer = started;
                preparing = CompletableFuture.runAsync(() -> {
                    try {
                        updates.prepare(offer, (done, total) -> {
                            if (started.sample(done, total)) {
                                Platform.runLater(() -> onTransfer.run());
                            }
                        });
                    } catch (IOException e) {
                        throw new CompletionException(e);
                    }
                });
                watch.run();
            });
            navigator.focus(0);
        };
        // 2: prepared; install on the press.
        step[2] = () -> {
            Updates.Offer offer = updates.known().orElseThrow();
            status.setText(offer.headline());
            whatsNew.accept(offer);
            detail.setText(source ? "Pulled. Restart to rebuild with the changes; that takes a minute."
                    : android ? "Downloaded. Android will ask whether to install it."
                    : "Downloaded and checked. The game closes, installs it and opens again.");
            next.accept(android ? "Install" : source ? "Restart" : "Install and restart", () -> {
                try {
                    if (updates.install(offer)) {
                        exitForUpdate();
                    } else {
                        detail.setText("If Android asks to allow installs from Space Case, allow it, then "
                                + "come back and choose Install again.");
                    }
                } catch (IOException | RuntimeException e) {
                    failed.accept(e);
                }
            });
            navigator.focus(0);
        };

        if (updates.known().isPresent()) {
            step[1].run();
        } else {
            step[0].run();
        }
    }

    /**
     * Closes the game so the update's script can replace it. The script waits for this process to
     * end, so if anything is still holding it a few seconds on, it is ended outright: settings have
     * been saved by then and every other store flushes as it is written.
     */
    private void exitForUpdate() {
        exit();
        Thread stop = new Thread(() -> {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            System.exit(0);
        }, "update-exit");
        stop.setDaemon(true);
        stop.start();
        Platform.exit();
    }

    public void showHelp() {
        VBox lines = new VBox(7);
        lines.setAlignment(Pos.CENTER_LEFT);
        List<String> rows = List.of(
                "PLAYER 1        " + movementKeys(1) + "          fire: " + fireKey(1),
                "PLAYER 2        " + movementKeys(2) + "          fire: " + fireKey(2),
                "",
                "Single player accepts either those keys or the arrows,",
                "and fires with SPACE as well. Rebind any of them under",
                "Settings, Keyboard.",
                "",
                "ESCAPE          pause / resume        F11   fullscreen",
                "M               mute / unmute",
                "MENUS           arrows or W/S, Enter to choose",
                "CONTROLLERS     stick or d-pad, " + padButton(PadAction.FIRE) + " to fire,",
                "                " + padButton(PadAction.PAUSE) + " to pause. First pad is player",
                "                one. Rebind under Settings, Controller.",
                "",
                "Shoot asteroids and enemy ships for points. Enemies drop",
                "pickups: tri-shot, rockets, shield, speed, health or an",
                "extra life. The mega laser is rarer and only heavy hulls",
                "and flagships carry one. Tri-shot stacks to five streams,",
                "the shield soaks a set amount of damage, and everything",
                "you are carrying is lost when you die or reach the next",
                "level. Every level fields its own defenders and ends with",
                "its own flagship, which changes attack pattern as you wear",
                "it down. Some are flown side-on, and some thread rock that",
                "closes in from both sides -- the walls hurt. Kill the",
                "flagship for a debrief, bonuses, rank and the garage.",
                "",
                "UNIVERSE        the campaign is galaxies of ten levels.",
                "                Clear a level to open the next; clear all",
                "                ten to open the next galaxy. A run is one",
                "                galaxy, so finishing one ends it.",
                "",
                "SAVING          checkpoints each level. Continue resumes;",
                "                the Universe Map replays any level you have",
                "                cleared, in the ship you have now. Pause to",
                "                save to one of three slots.",
                "",
                "PILOTS          name both seats from the start menu. Level",
                "                bonuses build a career score and your rank,",
                "                and buy upgrades in the garage.",
                "",
                "In Battle, player one holds the left, player two the",
                "right. Rocks and pickups fly in from every side,",
                "friendly fire is on. Last player with lives wins.");
        for (String row : rows) {
            lines.getChildren().add(MenuScreen.caption(row, 13, Tokens.TEXT_MUTED));
        }

        MenuButton back = new MenuButton("Back", this::showExtras);
        MenuPanel panel = new MenuPanel(back);
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(this::showExtras);

        StackPane root = MenuScreen.build("HELP", lines, panel);
        show(root, navigator::handleKey);
    }

    public void startGame(GameMode mode) {
        startGame(mode, null);
    }

    /** @param resume a checkpoint or level-select replay to start from, or null for level one */
    public void startGame(GameMode mode, SaveSlot resume) {
        stopActiveGame();
        sounds.playMusic(mode.musicFor(resume != null ? resume.level() : Level.values()[0]));

        // One seed per run, written into the recording, so the leaderboard can replay the run.
        long seed = random.nextLong();
        GameScreen screen = new GameScreen(mode, settings, sounds, pilots, highScores, saves,
                new Random(seed), resume, this::showStartMenu, this::showGameOver, this::padStatus);
        screen.loop().setRecorder(new Replay.Recorder(new Replay.Header(seed, mode, settings.difficulty(),
                false, resume != null, mode.rules().playerCount())));
        screen.setSticks(gamepad == null ? null : gamepad::latestForPlayer);
        activeGame = screen;
        show(screen.root(), null);
        // The scene must already be on the stage before input attaches; it listens for focus loss.
        screen.attachInput(stage.getScene());
        screen.start();
    }

    /**
     * Hands a fresh game everything the network decided, then lets it run like any other.
     *
     * The five calls below are the whole of what makes a game networked. Everything else -- the
     * renderer, the phases, the garage, the debrief -- is the code a single player has always run.
     */
    private void beginNetworkedGame(LobbyModel model, LevelStart opening) {
        RelayClient relay = lobbyRelay;
        // Handed to the game, so closeLobby() below must not shut its socket.
        lobbyRelay = null;
        closeLobby();
        stopActiveGame();
        startNetworkedGame(relay, opening, null);
    }

    /**
     * Builds the game the terms describe and puts this machine's pilot in it.
     *
     * Everything a peer could read differently comes from {@code terms}: who is flying, in what,
     * on which level, at what difficulty, from which tick. That is what lets the same call open a
     * match from the lobby, seat a pilot who arrived while one was already under way, and rebuild
     * every machine's game when the pilots change between levels.
     *
     * @param previous the game these terms replace, whose socket and lockstep carry on; null when
     *                 a match opens
     */
    private void startNetworkedGame(RelayClient relay, LevelStart terms, NetworkedGame previous) {
        List<Integer> seats = terms.seats();
        int localShip = NetworkedGame.shipOf(seats, relay.welcome().slot());

        // Not stopActiveGame(): that leaves the room, and this pilot is staying in it.
        if (activeGame != null) {
            activeGame.stop();
            activeGame = null;
        }
        networked = null;
        sounds.playMusic(GameMode.COOP.musicFor(terms.slot().level()));

        NetSetup setup = new NetSetup(terms.difficulty(), pilotNamesFor(relay, seats),
                terms.loadouts(), terms.resumeTick(), localShip);
        GameScreen screen = new GameScreen(GameMode.COOP, settings, sounds, pilots, highScores,
                saves, new Random(terms.seed()), terms.slot(), this::showStartMenu,
                this::showGameOver, this::padStatus, setup);
        GameLoop loop = screen.loop();
        // Each callback fires inside the loop's own frame, so each defers: tearing a loop down
        // from within its own step leaves it finishing a frame on a screen that is gone. And each
        // checks it is still this game's business by the time it runs.
        NetworkedGame[] self = new NetworkedGame[1];
        NetworkedGame.Events events = new NetworkedGame.Events(
                next -> Platform.runLater(() -> {
                    if (networked == self[0]) {
                        startNetworkedGame(relay, next, self[0]);
                    }
                }),
                () -> Platform.runLater(() -> {
                    if (networked == self[0]) {
                        showGroupBoard("The group carried on without you.");
                    }
                }),
                () -> Platform.runLater(() -> {
                    if (networked == self[0]) {
                        showGroupBoard("The host left, so the group has closed.");
                    }
                }));
        NetworkedGame net = NetworkedGame.begin(relay, terms,
                () -> loop.sampleLocal(localShip),
                loop::checkpoint, loop::nextCheckpoint, this::localLoadoutCode, previous, events);
        self[0] = net;

        loop.setStepGate(net.stepGate());
        loop.setIntentSource(net.intents());
        loop.setLevelHandshake(net.handshake());
        loop.setTickObserver(net.tickObserver());

        loop.setNetStatus(net::status);
        // Everyone but the pilot who opened the group is there to help, and is paid for it.
        loop.setHelper(!net.isHost());
        // A run that opens past the first level, or was rebuilt around a new roster, is marked
        // resumed: the verifier cannot replay it from nothing, and an unmarked row is the honest
        // outcome where a failed check would call a clean run a cheat.
        boolean resumed = previous != null || terms.slot().level() != Level.values()[0];
        loop.setRecorder(new Replay.Recorder(new Replay.Header(terms.seed(), GameMode.COOP,
                terms.difficulty(), false, resumed, seats.size())));
        networked = net;
        activeGame = screen;
        show(screen.root(), null);
        screen.attachInput(stage.getScene());
        screen.start();
    }

    /**
     * One name per ship. This machine's pilot flies under their own name, which is the record
     * their credits and career are written to.
     */
    private List<String> pilotNamesFor(RelayClient relay, List<Integer> seats) {
        List<String> names = new ArrayList<>();
        for (int slot : seats) {
            names.add(slot == relay.welcome().slot() ? pilots.name(1)
                    : relay.names().getOrDefault(slot, "PILOT " + slot));
        }
        return names;
    }

    /** Drops a lobby's socket, unless a game has already taken it over. */
    private void closeLobby() {
        if (lobbyJoin != null) {
            lobbyJoin.cancel(true);
            lobbyJoin = null;
        }
        if (lobbyRelay != null) {
            // Leaving rather than hanging up, so the seat is free for the next pilot at once
            // instead of being held a minute for a connection that is not coming back.
            lobbyRelay.leave();
            lobbyRelay = null;
        }
    }

    /**
     * The post-campaign run: no galaxy borders, and {@code Level.next} wrapping forever.
     *
     * Started fresh from the first level rather than resumed, and never checkpointed, because it is
     * not campaign progress -- it is the arcade ladder the game was before it had an ending, kept
     * because the loop escalation that drives it is already written and tuned.
     */
    private void startEndless(GameMode mode) {
        stopActiveGame();
        sounds.playMusic(mode.musicFor(Level.values()[0]));
        long seed = random.nextLong();
        GameScreen screen = new GameScreen(mode, settings, sounds, pilots, highScores, saves,
                new Random(seed), null, this::showStartMenu, this::showGameOver, this::padStatus, true);
        screen.loop().setRecorder(new Replay.Recorder(new Replay.Header(seed, mode, settings.difficulty(),
                true, false, mode.rules().playerCount())));
        screen.setSticks(gamepad == null ? null : gamepad::latestForPlayer);
        activeGame = screen;
        show(screen.root(), null);
        screen.attachInput(stage.getScene());
        screen.start();
    }

    private void showGameOver(RoundResult result) {
        // Before stopActiveGame, which is what closes the socket and forgets which seat this
        // machine was flying.
        submitToBoard(result);
        stopActiveGame();
        // A cleared galaxy earns its scene before the numbers.
        if (result.galaxyCleared()) {
            playCutscene(Cutscene.after(result.level().galaxy()), () -> showResults(result));
        } else {
            showResults(result);
        }
    }

    private void showResults(RoundResult result) {
        sounds.playMusic(MusicCue.MENU);
        sounds.play(SoundFx.GAME_OVER);

        boolean record = highScores.submit(result.mode(), result.bestScore());
        String heading = result.galaxyCleared()
                ? "GALAXY CLEARED"
                : result.winningPlayerNumber() > 0
                        ? "PLAYER " + result.winningPlayerNumber() + " WINS"
                        : "GAME OVER";

        // A card that celebrates the number rather than listing it: the best score large and
        // counting up, the record called out, the detail underneath.
        int best = result.bestScore();
        Text score = new Text(settings.reducedFlash() ? String.format("%,d", best) : "0");
        score.setFont(javafx.scene.text.Font.font(Assets.displayFontFamily(), 64));
        score.setFill(Tokens.BRAND);
        if (!settings.reducedFlash()) {
            javafx.beans.property.SimpleDoubleProperty shown = new javafx.beans.property.SimpleDoubleProperty(0);
            shown.addListener((property, old, value) -> score.setText(String.format("%,d", Math.round(value.doubleValue()))));
            new javafx.animation.Timeline(new javafx.animation.KeyFrame(Duration.millis(900),
                    new javafx.animation.KeyValue(shown, best, Interpolator.EASE_OUT))).play();
        }

        VBox summary = MenuScreen.card(
                MenuScreen.caption(result.mode().label().toUpperCase(java.util.Locale.ROOT), Tokens.SIZE_SMALL, Tokens.LABEL),
                score);
        if (record) {
            Text badge = MenuScreen.caption("\u2605  NEW BEST", Tokens.SIZE_ROW, Tokens.WARN);
            summary.getChildren().add(badge);
        } else {
            summary.getChildren().add(MenuScreen.caption(
                    String.format("Best   %,d", highScores.best(result.mode())), Tokens.SIZE_BODY, Tokens.TEXT_FAINT));
        }
        if (result.scores().size() > 1) {
            for (int i = 0; i < result.scores().size(); i++) {
                summary.getChildren().add(MenuScreen.caption(
                        String.format("Player %d   %,d", i + 1, result.scores().get(i)), Tokens.SIZE_ROW, Color.WHITE));
            }
        }
        Galaxy reached = result.level().galaxy();
        Text levelName = MenuScreen.caption(result.level().label().toUpperCase(), Tokens.SIZE_HEADING,
                Color.web(reached.accent()));
        levelName.setFont(Assets.fitted(reached.titleFace(), Tokens.SIZE_HEADING,
                levelName.getText(), 420));
        summary.getChildren().add(levelName);
        String progress = "Level " + result.level().number()
                + "   \u00b7   " + result.wavesSurvived() + " waves"
                + (result.loop() > 1 ? "   \u00b7   loop " + result.loop() : "");
        summary.getChildren().add(MenuScreen.caption(progress, Tokens.SIZE_BODY, Tokens.TEXT_DIM));

        // A cleared galaxy is a finish, not a defeat, so the first row moves the player onward
        // instead of offering the run they have just completed all over again.
        Galaxy done = result.level().galaxy();
        Galaxy next = done.next();
        MenuButton onward = result.galaxyCleared()
                ? (next != null && saves.isGalaxyUnlocked(result.mode(), next)
                        ? new MenuButton("On to " + next.label(),
                                () -> showSystemMap(result.mode(), next))
                        : new MenuButton("Universe Map", () -> showGalaxySelect(result.mode())))
                : new MenuButton("Play Again", () -> startGame(result.mode()));
        MenuButton menu = new MenuButton("Main Menu", this::showStartMenu);
        MenuPanel panel = new MenuPanel(onward, menu);
        MenuNavigator navigator = panel.navigator();
        navigator.setOnBack(this::showStartMenu);

        StackPane root = MenuScreen.build(heading, summary, panel);
        show(root, navigator::handleKey);
    }

    /**
     * Posts this machine\'s run to the board, and does not wait to hear how it went.
     *
     * Fire and forget on a background thread, because the score is already recorded locally by
     * {@code prefs.HighScores}: a board that cannot be reached should cost a row on a screen
     * nobody has open, not a pause on the one they are looking at.
     *
     * <b>The local seat, never every seat.</b> Same rule as {@code GameLoop.scoreLevel}, and for
     * the same reason -- every peer simulates every player, so four machines each posting four
     * scores would put one run on the board sixteen times, four of them under the wrong pilot.
     */
    private void submitToBoard(RoundResult result) {
        int seat = networked == null ? 1 : networked.localSeat();
        if (seat < 1 || seat > result.scores().size()) {
            return;
        }
        int score = result.scores().get(seat - 1);
        if (score <= 0) {
            // Nothing to say about a run that scored nothing, and it would otherwise take a board
            // row from somebody who played.
            return;
        }
        // Online this machine's pilot is pilot one whatever ship the room gave them.
        String name = pilots.name(networked == null ? seat : 1);
        String player = account.id();
        GameMode mode = result.mode();
        URI base = RelayClient.defaultBase();
        byte[] replay = result.replay();
        Difficulty difficulty = result.difficulty();
        CompletableFuture.runAsync(() -> Cloud.submit(base, player, mode, difficulty, name, score, replay));
    }

    public void exit() {
        stopActiveGame();
        settings.save();
        stage.close();
    }

    /** Shuts SDL and the audio thread down with the window. */
    public void shutdown() {
        if (gamepad != null) {
            gamepad.stop();
            gamepad = null;
        }
        sounds.shutdown();
    }

    /**
     * What SDL currently recognises, for the value column of the settings screen's Pads row.
     *
     * SDL only opens a pad it has a mapping for, so an unrecognized controller is indistinguishable
     * here from no controller at all -- Jamepad binds no raw joystick count. Saying so plainly, and
     * pointing at the fix, is worth more than a bare "none": a player whose pad is plugged in and
     * lit up otherwise has nothing to go on.
     */
    private String padStatus() {
        if (gamepad == null) {
            return "unavailable";
        }
        if (gamepad.recognizedPads() == 0) {
            return "none recognized -- see README";
        }
        StringBuilder text = new StringBuilder();
        for (int slot = 0; slot < 2; slot++) {
            String name = gamepad.padName(slot);
            if (name != null) {
                if (text.length() > 0) {
                    text.append("  ");
                }
                text.append('P').append(slot + 1).append(' ').append(name);
            }
        }
        return text.toString();
    }

    private void stopActiveGame() {
        if (activeGame != null) {
            activeGame.stop();
            activeGame = null;
        }
        // The socket outlives the screen by design -- the game owns it once the lobby hands it over
        // -- so leaving a round is what finally closes it.
        if (networked != null) {
            // Leaving, not hanging up: the others carry on without a pause and the seat is free
            // for the next pilot at once. When the pilot leaving is the host, the group closes.
            networked.leave();
            networked = null;
        }
    }

    /**
     * Installs a screen. The handler, when supplied, receives key presses and reports whether it used
     * them; game screens pass null because {@link com.hashimjacobs.spacecase.engine.InputState} takes
     * the keyboard instead.
     *
     * A predicate rather than a {@link MenuNavigator} so a screen can compose one with something else
     * -- the pilots, cloud save and lobby screens put an {@code OnScreenKeyboard} in front of the
     * navigator while one is open, and the rebinding screen puts its key capture there.
     */
    private void show(Parent root, Predicate<KeyCode> keys) {
        if (screenPulse != null) {
            screenPulse.stop();
            screenPulse = null;
        }
        stage2d.getChildren().setAll(root);
        widen();

        Scene scene = stage.getScene();
        if (scene == null) {
            scene = new Scene(shell, GameConfig.WIDTH, GameConfig.HEIGHT, Color.BLACK);
            stage.setScene(scene);
            installFullscreenShortcut(scene);
            if (OnAndroid.ACTIVE) {
                installAndroidController(scene);
            }
            trackWindowSize(scene);
            // Feeds this Scene rather than any one screen, so it needs no re-attaching between
            // rounds -- unlike InputState, whose handlers the screens swap.
            gamepad = Gamepad.start(scene, settings);
        }
        if (keys == null) {
            scene.setOnKeyPressed(null);
            scene.setOnKeyReleased(null);
            return;
        }
        // Gated, so a held stick or arrow walks the menu instead of racing through it. A fresh gate
        // per screen is what makes the first push after arriving here immediate. The release handler
        // is what keeps quick tapping responsive: without it the gate would have to guess at when a
        // key came up, and would eat the second of two fast presses.
        MenuRepeat gated = MenuRepeat.gate(keys);
        // ponytail: keys and pad only; mouse clicks stay silent -- add a hook in MenuButton if missed.
        scene.setOnKeyPressed(event -> {
            KeyCode code = event.getCode();
            if (gated.test(code)) {
                event.consume();
                if (!gated.passed()) {
                    return;     // a held key's swallowed repeat: nothing moved, so nothing to hear
                }
                boolean select = code == KeyCode.ENTER || code == KeyCode.SPACE;
                sounds.play(select ? SoundFx.MENU_SELECT : SoundFx.MENU_MOVE);
            }
        });
        scene.setOnKeyReleased(event -> gated.release(event.getCode()));
    }

    /**
     * A filter rather than a handler, so fullscreen works on every screen without each one having to
     * cooperate -- filters run before the scene's key handler consumes anything.
     */
    private void installFullscreenShortcut(Scene scene) {
        scene.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() != KeyCode.F11) {
                return;
            }
            stage.setFullScreen(!stage.isFullScreen());
            event.consume();
        });
    }

    /**
     * The Android TV controller, handed to the same pad reader the desktop polls.
     *
     * Android gives JavaFX the D-pad (and the left stick, which Android turns into D-pad presses)
     * as the arrows, which the game already answers to. The buttons arrive as key codes instead:
     * A, B and X as JavaFX's GAME_ codes, and the rest -- which JavaFX has no code for and used to
     * drop, Start among them -- as the function keys {@code TvActivity} re-sends them as. Each is
     * turned back into its button here and offered to {@link Gamepad}, so the bindings, pause and
     * the controller screen behave as they do on the desktop.
     *
     * ponytail: every pad is player one's -- JavaFX key events carry no device. Give TvActivity a
     * second set of codes per device if two pads on one television ever matter. The right stick
     * and analog travel do not arrive at all.
     */
    private void installAndroidController(Scene scene) {
        java.util.Map<KeyCode, PadButton> buttons = java.util.Map.ofEntries(
                java.util.Map.entry(KeyCode.GAME_A, PadButton.A),
                java.util.Map.entry(KeyCode.GAME_B, PadButton.B),
                java.util.Map.entry(KeyCode.GAME_D, PadButton.X),
                // The same table, the other way round, is in src/android/dalvik TvActivity.java.
                java.util.Map.entry(KeyCode.F1, PadButton.Y),
                java.util.Map.entry(KeyCode.F2, PadButton.LEFT_BUMPER),
                java.util.Map.entry(KeyCode.F4, PadButton.RIGHT_BUMPER),
                java.util.Map.entry(KeyCode.F5, PadButton.START),
                java.util.Map.entry(KeyCode.F6, PadButton.BACK),
                java.util.Map.entry(KeyCode.F7, PadButton.LEFT_TRIGGER),
                java.util.Map.entry(KeyCode.F8, PadButton.RIGHT_TRIGGER),
                java.util.Map.entry(KeyCode.F9, PadButton.LEFT_STICK),
                java.util.Map.entry(KeyCode.F10, PadButton.RIGHT_STICK));
        java.util.Set<PadButton> down = java.util.EnumSet.noneOf(PadButton.class);
        scene.addEventFilter(KeyEvent.ANY, event -> {
            PadButton button = buttons.get(event.getCode());
            if (button == null || event.getEventType() == KeyEvent.KEY_TYPED) {
                return;
            }
            event.consume();
            if (event.getEventType() == KeyEvent.KEY_PRESSED) {
                down.add(button);
            } else {
                down.remove(button);
            }
            // Android repeats a held button, and each repeat lands here: that is what stands in
            // for the desktop's per-frame poll and its re-sending of held keys.
            gamepad.offer(0, new PadState(
                    true, 0, 0, false, false, false, false, down));
        });
    }

    /** Window heights the Resolution row offers, before Fit to screen and Fullscreen. */
    private static final int[] WINDOW_HEIGHTS = {720, 864, 1080, 1296, 1440, 1728, 2160};
    /** Room left for the title bar and dock when deciding whether a window size fits. */
    private static final double CHROME = 48;

    /** The window sizes that fit this screen, then {@link Settings#FIT_SCREEN} and {@link Settings#FULLSCREEN}. */
    static List<Integer> resolutions() {
        // ponytail: primary screen only; use Screen.getScreensForRectangle if a second monitor matters.
        javafx.geometry.Rectangle2D screen = javafx.stage.Screen.getPrimary().getVisualBounds();
        List<Integer> options = new ArrayList<>();
        for (int height : WINDOW_HEIGHTS) {
            if (height + CHROME <= screen.getHeight() && widthFor(height) <= screen.getWidth()) {
                options.add(height);
            }
        }
        options.add(Settings.FIT_SCREEN);
        options.add(Settings.FULLSCREEN);
        return options;
    }

    static String resolutionLabel(int height) {
        return height == Settings.FULLSCREEN ? "Fullscreen"
                : height == Settings.FIT_SCREEN ? "Fit to screen"
                : widthFor(height) + " \u00d7 " + height;
    }

    private static long widthFor(int height) {
        return Math.round(height * GameConfig.WIDTH / GameConfig.HEIGHT);
    }

    /**
     * Puts the window at the size {@link Settings#windowHeight} names. Any size stays sharp: the game
     * canvas re-rasterizes at whatever scale {@link #rescale} lands on.
     */
    public static void applyResolution(Stage stage, int height) {
        stage.setFullScreen(height == Settings.FULLSCREEN);
        stage.setMaximized(height == Settings.FIT_SCREEN);
        Scene scene = stage.getScene();
        if (height > 0 && scene != null) {
            // The stage's size includes its title bar; the scene's is what the game gets.
            double chromeWidth = Math.max(0, stage.getWidth() - scene.getWidth());
            double chromeHeight = Math.max(0, stage.getHeight() - scene.getHeight());
            stage.setWidth(widthFor(height) + chromeWidth);
            stage.setHeight(height + chromeHeight);
            stage.centerOnScreen();
        }
    }

    /** Scales the whole screen uniformly so 996x864 fits the window without distortion. */
    private void trackWindowSize(Scene scene) {
        scene.widthProperty().addListener((observable, old, width) -> rescale(scene));
        scene.heightProperty().addListener((observable, old, height) -> rescale(scene));
        rescale(scene);
    }

    private void rescale(Scene scene) {
        double factor = Math.min(scene.getWidth() / GameConfig.WIDTH,
                scene.getHeight() / GameConfig.HEIGHT);
        if (factor <= 0 || !Double.isFinite(factor)) {
            return;
        }
        stage2d.setScaleX(factor);
        stage2d.setScaleY(factor);
        widen();
    }

    /** Marks a screen that must stay the arena's own width; see {@link #widen}. */
    private static final Object FIXED_WIDTH = new Object();

    /**
     * Gives the screen on show the window's whole width, in arena units.
     *
     * The arena is nearly square and a television is not. Scaling 996x864 to fit leaves a bar each
     * side, so on a wider window the screen is told it is that much wider instead: a menu spreads
     * its backdrop to the edges and keeps its column in the middle, and the game screen keeps its
     * arena in the middle and gives the room either side to its side bars. Height never changes, so
     * nothing a screen lays out vertically moves, and at the arena's own shape this does nothing.
     */
    private void widen() {
        Scene scene = stage.getScene();
        double factor = stage2d.getScaleX();
        if (scene == null || factor <= 0 || stage2d.getChildren().isEmpty()) {
            return;
        }
        if (stage2d.getChildren().get(0) instanceof Region screen && screen.getUserData() != FIXED_WIDTH) {
            screen.setPrefSize(Math.max(GameConfig.WIDTH, Math.floor(scene.getWidth() / factor)),
                    GameConfig.HEIGHT);
        }
    }
}
