package dev.tradecore;

import static dev.tradecore.Book.*;
import static dev.tradecore.Book.Side.*;
import static dev.tradecore.Book.Type.*;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/**
 * Exercise a separate synthetic command file and compare every receipt and the full terminal state.
 */
public class Replay {
  static final int COUNT = 1000000;
  static final Type[] TYPES = Type.values();

  static void digest(MessageDigest hash, Object o) {
    hash.update(o.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    hash.update((byte) 10);
  }

  public static void main(String[] args) throws Exception {
    var original = new Book();
    var copy = new Book();
    var path = Files.createTempFile("tradecore-", ".bin");
    var rand = new Random(89347);
    var expected = MessageDigest.getInstance("SHA-256");
    var actual = MessageDigest.getInstance("SHA-256");
    long fills = 0, cancels = 0, submits = 0;
    try {
      try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path)))) {
        long id = 0;
        while (submits < COUNT) {
          int owner = rand.nextInt(128);
          Side side = rand.nextBoolean() ? BUY : SELL;
          int price = 10000 + rand.nextInt(201) - 100;
          boolean market = rand.nextInt(10) == 0;
          var c =
              new Command(
                  market ? MARKET : LIMIT, side, market ? 0 : price, rand.nextInt(100) + 1, 0);
          var receipt = record(out, original, ++id, owner, c);
          submits++;
          fills += receipt.fills().size();
          digest(expected, receipt);
          if (receipt.status() == Status.OPEN && rand.nextInt(5) == 0) {
            var cancel =
                record(out, original, ++id, owner, new Command(CANCEL, null, 0, 0, id - 1));
            if (cancel.status() != Status.CANCELLED) throw new AssertionError();
            digest(expected, cancel);
            cancels++;
          }
        }
      }
      long start = System.nanoTime();
      try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
        for (long i = 1; i <= submits + cancels; i++) {
          int owner = in.readInt();
          Type type = TYPES[in.readByte()];
          int side = in.readByte();
          Command c =
              new Command(
                  type,
                  side == 0 ? BUY : side == 1 ? SELL : null,
                  in.readInt(),
                  in.readInt(),
                  in.readLong());
          digest(actual, copy.apply(i, "user" + owner, c));
        }
        if (in.read() != -1) throw new AssertionError();
      }
      long ms = (System.nanoTime() - start) / 1000000;
      String a = HexFormat.of().formatHex(expected.digest()),
          b = HexFormat.of().formatHex(actual.digest());
      if (!a.equals(b) || !copy.state().equals(original.state()))
        throw new AssertionError("Replay mismatch");
      System.out.printf(
          """
{"orders":%d,"cancels":%d,"fills":%d,"replayWithDigestMs":%d,"receiptDigest":"%s","replayedDigest":"%s","fullStateEqual":true}
""",
          submits, cancels, fills, ms, a, b);
    } finally {
      Files.deleteIfExists(path);
    }
  }

  static Receipt record(DataOutputStream out, Book book, long id, int owner, Command c)
      throws Exception {
    out.writeInt(owner);
    out.writeByte(c.type().ordinal());
    out.writeByte(c.side() == null ? 2 : c.side().ordinal());
    out.writeInt(c.price());
    out.writeInt(c.quantity());
    out.writeLong(c.target());
    return book.apply(id, "user" + owner, c);
  }
}
