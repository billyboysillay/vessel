# Vessel Moveset (Fabric 1.20.1)

A Minecraft take on the Vessel moveset from Jujutsu Shenanigans (Roblox).

## Build
Needs JDK 17+. From this folder:  `gradle wrapper && ./gradlew build`
(or import into IntelliJ as a Gradle project). Jar ends up in `build/libs/`.
Install with Fabric Loader 0.15+ and Fabric API 0.92.2+1.20.1.

## Use
`/vessel` toggles the moveset. `/vessel fill` fills the King of Curses bar (testing).
Default keys (rebindable under Controls > Vessel Moveset):
R special | Z X C V moves 1-4 | G awaken | left click = Shrine slash while awakened.

Base: Combat Instincts (feint), Cursed Strikes (air variant if airborne), Crushing Blow (air variant),
Divergent Fist (press again = Black Flash; hit on the back chains up to 4), Manji Kick (counter).
Awakened (60s): Cleave (R), Dismantle (air variant; Sneak+Z after using Cleave+Open+Rush = World Cutting Slash),
Open, Rush, Malevolent Shrine.

Tuning: `Abilities.SCALE` (Roblox damage -> Minecraft damage, default 0.3).
