package com.limelight;

import java.io.IOException;
import java.util.logging.FileHandler;
import java.util.logging.Logger;

public class LimeLog {
    private static final Logger LOGGER = Logger.getLogger(LimeLog.class.getName());

    public static void info(String msg) {
        LOGGER.info(msg);
    }
    
    public static void warning(String msg) {
        LOGGER.warning(msg);
    }
    
    public static void severe(String msg) {
        LOGGER.severe(msg);
    }

    public static void e(String tag, String msg) {
        LOGGER.severe(tag + ": " + msg);
    }

    public static void e(String tag, String msg, Throwable tr) {
        LOGGER.severe(tag + ": " + msg);
        if (tr != null) {
            LOGGER.log(java.util.logging.Level.SEVERE, msg, tr);
        }
    }

    public static void i(String tag, String msg) {
        LOGGER.info(tag + ": " + msg);
    }

    public static void v(String tag, String msg) {
        LOGGER.fine(tag + ": " + msg);
    }

    public static void w(String tag, String msg) {
        LOGGER.warning(tag + ": " + msg);
    }

    public static void d(String tag, String msg) {
        LOGGER.fine(tag + ": " + msg);
    }
    
    public static void setFileHandler(String fileName) throws IOException {
        LOGGER.addHandler(new FileHandler(fileName));
    }
}
