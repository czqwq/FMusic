package com.Lilith.FMusic.server.core.command.sub;

import com.Lilith.FMusic.server.core.command.ACommand;
import com.Lilith.FMusic.server.core.music.DirectMusic;
import com.Lilith.FMusic.server.core.saves.SaveTask;

public class CommandUrl extends ACommand {

    @Override
    public void execute(Object sender, String name, String[] args) {
        if (args.length != 2) {
            DirectMusic.message(sender, "fmusic.media.url_usage");
            return;
        }
        if (!DirectMusic.allowed(sender, name)) return;
        DirectMusic.message(sender, "fmusic.media.resolving");
        SaveTask.task(() -> DirectMusic.url(sender, name, args[1]));
    }
}
