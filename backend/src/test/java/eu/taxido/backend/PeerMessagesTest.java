package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

class PeerMessagesTest {
    @TempDir Path directory;
    @Test void readyPortIsPublishedWholeAndTemporaryFileIsConsumed() throws Exception {
        Path ready=directory.resolve("peer.ready");PeerMessages.publish(ready,"53711");
        assertThat(Files.readString(ready)).isEqualTo("53711");assertThat(directory.resolve("peer.ready.tmp")).doesNotExist();
    }
    @Test void concurrentReaderOnlySeesCompletePublishedMessages() throws Exception {
        String message="a".repeat(524288);var reading=new CountDownLatch(1);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var writer=executor.submit(()->{assertThat(reading.await(5,TimeUnit.SECONDS)).isTrue();for(int i=0;i<40;i++)PeerMessages.publish(directory.resolve("message-"+i),message);return null;});
            reading.countDown();long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            for(int i=0;i<40;i++) {
                Path result=directory.resolve("message-"+i);
                while(!Files.exists(result) && System.nanoTime()<deadline)Thread.sleep(1);
                assertThat(result).exists();
                assertThat(Files.readString(result).equals(message)).as("Complete peer message").isTrue();
                assertThat(directory.resolve("message-"+i+".tmp")).doesNotExist();
            }
            writer.get(10,TimeUnit.SECONDS);
        }
    }
}
