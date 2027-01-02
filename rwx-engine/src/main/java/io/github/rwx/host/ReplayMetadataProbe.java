package io.github.rwx.host;

import com.corrodinggames.rts.gameFramework.network.GameInputStream;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Read-only replay metadata probe. It mirrors the original ReplayEngine header and
 * GameSaver initial-save block reads just far enough to obtain the recorded game version
 * and the custom-units manifest (unit name, config hash, owning mod display title).
 * No game globals are modified and the full replay is never loaded.
 */
public final class ReplayMetadataProbe {

    public static final class UnitRecord {
        public final String name;
        public final int configHash;
        public final String modTitle;

        UnitRecord(String name, int configHash, String modTitle) {
            this.name = name;
            this.configHash = configHash;
            this.modTitle = modTitle;
        }
    }

    public static final class Result {
        public final String gameVersion;
        public final int protocolVersion;
        public final List<UnitRecord> units;
        public final List<String> modTitles;

        Result(String gameVersion, int protocolVersion, List<UnitRecord> units) {
            this.gameVersion = gameVersion == null ? "" : gameVersion;
            this.protocolVersion = protocolVersion;
            this.units = Collections.unmodifiableList(units);
            Set<String> mods = new LinkedHashSet<>();
            for (UnitRecord record : units) {
                if (record.modTitle != null && !record.modTitle.isEmpty()) mods.add(record.modTitle);
            }
            this.modTitles = Collections.unmodifiableList(new ArrayList<>(mods));
        }
    }

    private ReplayMetadataProbe() {}

    public static Result read(String filePath) throws IOException {
        File file = new File(filePath);
        try (FileInputStream fis = new FileInputStream(file);
             BufferedInputStream bis = new BufferedInputStream(fis);
             DataInputStream dis = new DataInputStream(bis)) {
            GameInputStream in = new GameInputStream(dis);
            String header = in.readUTF();
            if (!"rustedWarfareReplay".equals(header)) {
                throw new IOException("not a Rusted Warfare replay");
            }
            in.readInt(); // game version code
            int replayProtocol = in.readInt();
            in.setProtocolVersion(replayProtocol);
            String gameVersion = in.readUTF();
            in.readBoolean(); // isDemo
            in.startBlockNamed("gamesave");

            String saveHeader = in.readUTF();
            if (!"rustedWarfareSave".equals(saveHeader)) {
                throw new IOException("replay gamesave header mismatch");
            }
            in.readInt(); // unknown legacy int
            int saveProtocol = in.readInt();
            in.setProtocolVersion(saveProtocol);
            if (saveProtocol > 96) {
                throw new IOException("unsupported save protocol " + saveProtocol);
            }
            if (saveProtocol >= 5) in.readBoolean();
            if (saveProtocol >= 23) in.startBlockNamedWithCompression("saveCompression", true);

            ArrayList<UnitRecord> units = new ArrayList<>();
            if (saveProtocol >= 54) {
                in.startBlockNamed("customUnitsBlock");
                in.startBlockNamed("customUnits");
                boolean hasExtra = false;
                int manifestVersion = in.readInt();
                if (manifestVersion >= 2) {
                    hasExtra = in.readBoolean();
                    in.readBoolean();
                }
                int count = in.readInt();
                for (int i = 0; i < count; i++) {
                    String name = in.readUTF();
                    int configHash = in.readInt();
                    in.readBoolean();
                    String modTitle = in.readNullableString();
                    in.readLong(); // steamId
                    in.readLong(); // reserved
                    if (hasExtra) in.readNullableString();
                    units.add(new UnitRecord(name, configHash, modTitle));
                }
                in.endBlock("customUnits");
                in.endBlock("customUnitsBlock");
            }
            return new Result(gameVersion, replayProtocol, units);
        } catch (RuntimeException e) {
            throw new IOException("replay metadata read failed: " + e.getMessage(), e);
        }
    }
}
