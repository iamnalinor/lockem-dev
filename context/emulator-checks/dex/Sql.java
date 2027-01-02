import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class Sql {
  private static String resolveSql(String arg) throws Exception {
    if (arg.startsWith("@")) {
      return new String(Files.readAllBytes(new File(arg.substring(1)).toPath()), StandardCharsets.UTF_8).trim();
    }
    return arg;
  }

  private static void printCursor(Cursor c) {
    int cols = c.getColumnCount();
    StringBuilder hdr = new StringBuilder();
    for (int i = 0; i < cols; i++) {
      if (i > 0) hdr.append('|');
      hdr.append(c.getColumnName(i));
    }
    System.out.println(hdr);
    while (c.moveToNext()) {
      StringBuilder row = new StringBuilder();
      for (int i = 0; i < cols; i++) {
        if (i > 0) row.append('|');
        int type = c.getType(i);
        if (type == Cursor.FIELD_TYPE_NULL) {
          row.append("<NULL>");
        } else if (type == Cursor.FIELD_TYPE_BLOB) {
          byte[] b = c.getBlob(i);
          row.append("<BLOB:").append(b == null ? 0 : b.length).append(">");
        } else {
          String s = c.getString(i);
          row.append(s == null ? "" : s.replace('\n', ' ').replace('\r', ' '));
        }
      }
      System.out.println(row);
    }
  }

  public static void main(String[] args) {
    if (args.length < 3) {
      System.err.println("usage: Sql <db> <ro|rw|exec|tx> <sql|@file> [...]");
      System.exit(2);
    }
    String path = args[0];
    String mode = args[1];
    int flags = "ro".equals(mode) ? SQLiteDatabase.OPEN_READONLY : SQLiteDatabase.OPEN_READWRITE;
    SQLiteDatabase db = null;
    try {
      db = SQLiteDatabase.openDatabase(path, null, flags);
      if ("tx".equals(mode)) {
        // Each non-empty line in @file (or each arg) is executed in one atomic SQLite transaction.
        db.beginTransaction();
        try {
          for (int i = 2; i < args.length; i++) {
            String block = resolveSql(args[i]);
            for (String line : block.split("\n")) {
              String stmt = line.trim();
              if (!stmt.isEmpty()) {
                db.execSQL(stmt);
              }
            }
          }
          db.setTransactionSuccessful();
        } finally {
          db.endTransaction();
        }
        System.out.println("OK");
      } else if ("exec".equals(mode)) {
        for (int i = 2; i < args.length; i++) {
          String sql = resolveSql(args[i]);
          if (!sql.isEmpty()) {
            db.execSQL(sql);
          }
        }
        System.out.println("OK");
      } else {
        for (int i = 2; i < args.length; i++) {
          String sql = resolveSql(args[i]);
          if (!sql.isEmpty()) {
            try (Cursor c = db.rawQuery(sql, null)) {
              printCursor(c);
            }
          }
        }
      }
    } catch (Throwable t) {
      System.err.println("SQL_ERR: " + t.getClass().getName() + ": " + t.getMessage());
      System.exit(1);
    } finally {
      if (db != null) {
        try {
          db.close();
        } catch (Throwable ignored) {
        }
      }
    }
    System.exit(0);
  }
}
