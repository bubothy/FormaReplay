# FormaReplay
Server-side Minecraft replay plugin for Paper, designed for Geyser and Floodgate clients.

Development status: experimental. Target Minecraft 26.3–26.4; compatibility is not yet verified. No client mod required.

Commands: `/replay start`, `/replay stop`, `/replay list`, `/replay watch <id>`, `/replay pause`, `/replay speed <0.25-4>`, `/replay seek <seconds>`, `/replay exit`.

Recordings contain player positions and names. Restrict access to authorized staff. Playback uses non-interactive display entities in the recorded world; this initial implementation does not reconstruct terrain or provide private playback worlds.
