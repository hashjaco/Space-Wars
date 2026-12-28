# What's new

What changed for players, release by release. The bullets under a version's heading are what the
game's update screen lists under "What's new" before that release is installed: the release
workflow copies them into `update.txt`. So each is one line of at most 110 characters, in plain
words, about something a player would notice. The heading is the version in `pom.xml`.

## 2.10.1

- On-foot levels run at about 60 frames a second on the Raspberry Pi 5, up from about 30, solo or co-op
- On-foot fights stutter far less when a move or an enemy first appears
- The dark boxes around the Crucible Warden's slag pools are gone

## 2.10

- A progress bar shows how much of an update has downloaded, and how fast
- The update screen lists what is new before you install
- Updates are signed: the game installs only what its own release build published
- Leaving the update screen during a download no longer starts it over
- An update that takes longer than 20 seconds to download no longer fails part-way
