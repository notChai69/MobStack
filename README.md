<p align="center"><img src="icon.png" width="128"></p>

# MobStack

Client-side Fabric mod for Minecraft 26.3. When several mobs of the same type pile up in one spot, a small plate appears above the pile: a flat icon of the mob and the count, `×N`.

- Mobs in one block always count as one stack, overlapping neighbours are merged too.
- The number turns orange at the entity cramming limit and red above it.
- The server's cramming limit is detected automatically the first time a mob takes cramming damage. You can also set it by hand: `/mobstack limit <N>`.

![MobStack in game](docs/screenshot.jpg)

## Install

Requires Fabric Loader 0.20.1+, Fabric API and Java 25. Put the JAR into the `mods` folder. Works on any server, nothing is needed server-side.

## Build

```
./gradlew build
```

The JAR ends up in `build/libs`.

## License

MIT
