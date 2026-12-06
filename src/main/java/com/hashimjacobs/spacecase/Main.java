package com.hashimjacobs.spacecase;

import javafx.application.Application;
import javafx.stage.Stage;

import com.hashimjacobs.spacecase.asset.Assets;
import com.hashimjacobs.spacecase.asset.SoundBank;
import com.hashimjacobs.spacecase.asset.Sprite;
import com.hashimjacobs.spacecase.engine.GameLoop;
import com.hashimjacobs.spacecase.mode.GameMode;
import com.hashimjacobs.spacecase.mode.Level;
import com.hashimjacobs.spacecase.prefs.SaveSlot;
import com.hashimjacobs.spacecase.prefs.HighScores;
import com.hashimjacobs.spacecase.prefs.Pilots;
import com.hashimjacobs.spacecase.prefs.Settings;
import com.hashimjacobs.spacecase.scene.Cutscene;
import com.hashimjacobs.spacecase.scene.SceneRouter;

public final class Main extends Application {

    @Override
    public void start(Stage stage) {
        // First, so a hang during asset loading is reported too.
        FreezeWatchdog.install();
        Assets.load();
        Cutscene.fetchClips();

        Settings settings = Settings.load();
        SoundBank sounds = new SoundBank(settings);
        HighScores highScores = HighScores.load();
        Pilots pilots = Pilots.load();

        stage.setTitle("Space Case");
        stage.getIcons().add(Assets.image(Sprite.P1_STRAIGHT));
        stage.setMinWidth(560);
        stage.setMinHeight(500);
        stage.setFullScreenExitHint("Press F11 to leave fullscreen");
        // F11 is the way out; Escape belongs to the game's own back and pause.
        stage.setFullScreenExitKeyCombination(javafx.scene.input.KeyCombination.NO_MATCH);

        SceneRouter router = new SceneRouter(stage, settings, sounds, highScores, pilots);
        // --onfoot[=<mission>][,coop], e.g. --onfoot=forgeworks,coop: straight onto that stage
        // (the Undercity by default), looping, for feel-tuning.
        String onFoot = getParameters().getRaw().stream().filter(a -> a.startsWith("--onfoot")).findFirst().orElse(null);
        // --level=N[,boss]: solo straight into level N, optionally with its flagship already coming.
        // --garage: solo, opening in the garage. Both for looking at art, like --onfoot.
        String level = getParameters().getRaw().stream().filter(a -> a.startsWith("--level=")).findFirst().orElse(null);
        boolean garage = getParameters().getRaw().contains("--garage");
        // --bench=debrief|garage|flow[,coop]: that screen (or a level clear through both), driven on
        // its own, worst frame per second to stderr. See GameLoop.devBench.
        String bench = getParameters().getRaw().stream().filter(a -> a.startsWith("--bench=")).findFirst().orElse(null);
        if (bench != null) {
            String[] spec = bench.substring("--bench=".length()).split(",");
            GameLoop.devBench = spec[0];
            GameMode mode = spec.length > 1 && spec[1].equals("coop") ? GameMode.COOP : GameMode.SOLO;
            // The flow bench fights level 5's flagship, clears it, reads the debrief and shops.
            com.hashimjacobs.spacecase.engine.SpawnDirector.devBossNow = spec[0].equals("flow");
            router.startGame(mode, SaveSlot.forReplay(mode, Level.values()[spec[0].equals("flow") ? 4 : 0]));
        } else if (level != null || garage) {
            String[] spec = level == null ? new String[] {"1"} : level.substring("--level=".length()).split(",");
            com.hashimjacobs.spacecase.engine.SpawnDirector.devBossNow = spec.length > 1 && spec[1].equals("boss");
            GameLoop.devGarage = garage;
            router.startGame(GameMode.SOLO, SaveSlot.forReplay(GameMode.SOLO, Level.values()[Integer.parseInt(spec[0]) - 1]));
        } else if (onFoot != null) {
            GameLoop.devOnFoot = true;
            GameMode mode = onFoot.endsWith("coop") ? GameMode.COOP : GameMode.SOLO;
            String named = onFoot.contains("=") ? onFoot.substring(onFoot.indexOf('=') + 1).split(",")[0] : "";
            com.hashimjacobs.spacecase.onfoot.Mission mission = com.hashimjacobs.spacecase.onfoot.Mission.UNDERCITY;
            for (com.hashimjacobs.spacecase.onfoot.Mission m : com.hashimjacobs.spacecase.onfoot.Mission.values()) {
                if (m.name().equalsIgnoreCase(named.replace('-', '_'))) {
                    mission = m;
                }
            }
            router.startGame(mode, SaveSlot.forReplay(mode, mission.level()));
        } else if (getParameters().getRaw().contains("--update")) {
            // Straight onto the update screen, for trying an update against -Dspacecase.updateUrl.
            router.showUpdate(router::showStartMenu);
        } else {
            router.showStartMenu();
            router.checkForUpdatesAtLaunch();
        }

        stage.setOnHidden(event -> {
            settings.save();
            router.shutdown();
        });
        stage.show();
        // After show, so the title bar's size is known and the window can be sized around the game.
        SceneRouter.applyResolution(stage, settings.windowHeight());
    }

    /** Lets the last queued preference writes reach the disk before the JVM goes. */
    @Override
    public void stop() {
        com.hashimjacobs.spacecase.prefs.PrefsWriter.drain();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
