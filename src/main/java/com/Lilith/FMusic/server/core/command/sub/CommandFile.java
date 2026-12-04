package com.Lilith.FMusic.server.core.command.sub;

import com.Lilith.FMusic.server.core.command.ACommand;
import com.Lilith.FMusic.server.core.music.DirectMusic;

/** File commands are consumed on the sender's client. Never read a server path on request. */
public class CommandFile extends ACommand {

    @Override
    public void execute(Object sender, String name, String[] args) {
        DirectMusic.message(sender, "fmusic.media.client_required");
    }
}
