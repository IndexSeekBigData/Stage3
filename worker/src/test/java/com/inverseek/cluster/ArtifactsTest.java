package com.inverseek.cluster;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ArtifactsTest {
    @TempDir Path temp;
    @Test void immutableOutputsRejectTraversalPartialReadsAndCorruption() throws Exception {
        var storage=new Artifacts(temp,"H1","machine-one"); byte[] bytes="verified artifact".getBytes(StandardCharsets.UTF_8);
        String hash=Artifacts.sha(bytes), revision="a".repeat(64), token="b".repeat(32);
        String key="raw-1-"+revision+"-"+token+"-"+hash;
        var first=storage.put(key,bytes); assertEquals(first,storage.put(key,bytes)); assertArrayEquals(bytes,storage.get(key));
        assertThrows(IllegalArgumentException.class,()->storage.get("../"+key));
        assertThrows(IllegalArgumentException.class,()->storage.get("write.partial"));
        assertThrows(IllegalArgumentException.class,()->storage.put(key,new byte[]{1,2,3}));
        Files.writeString(temp.resolve(key),"corrupt"); assertThrows(java.io.IOException.class,()->storage.get(key));
        assertThrows(java.nio.charset.CharacterCodingException.class,()->Artifacts.utf8(new byte[]{(byte)0xC3,0x28}));
    }
    @Test void physicalPlacementRejectsTwoLogicalIdsOnOneMachine() {
        String hash="a".repeat(64),token="b".repeat(32),key="raw-1-"+hash+"-"+token+"-"+hash;
        var holders=List.of(new Replication.Receipt("H1","same-machine",key,hash,10),new Replication.Receipt("H2","same-machine",key,hash,10));
        var manifest=new Replication.Manifest(1,"inverseek-search-v1","physical","ingestion/1/"+hash,1,hash,1,token,key,hash,10,hash,holders,Instant.now().toString());
        assertThrows(IllegalArgumentException.class,manifest::validate);
    }
}
