package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Size;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 枚举本机所有可用摄像头，含 USB/外接（Camera2 的 LENS_FACING_EXTERNAL）。
 *
 * 外接相机在 Android 9+ 由 vendor 的 camera HAL 暴露，UVC 摄像头插上后
 * 通常会出现一个新的 camera id，LENS_FACING = EXTERNAL(2)。
 * 部分机型（尤其 MIUI 精简相机）不集成 external camera，此时下拉里就只有前后摄，
 * 这是设备 HAL 的能力边界，不是本 App 的问题。
 */
public class CameraDevices {

    public static CameraManager mgr(Context c) {
        return (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
    }

    /** 返回 JSON 数组：[{id,facing,label,orientation,maxW,maxH}] */
    public static String json(Context ctx) {
        JSONArray arr = new JSONArray();
        try {
            CameraManager cm = mgr(ctx);
            String[] ids = cm.getCameraIdList();
            int backNo = 0, frontNo = 0, extNo = 0;
            for (String id : ids) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("id", id);

                    CameraCharacteristics ch = cm.getCameraCharacteristics(id);
                    Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                    String facingName = "unknown";
                    if (facing != null) {
                        if (facing == CameraCharacteristics.LENS_FACING_BACK) facingName = "back";
                        else if (facing == CameraCharacteristics.LENS_FACING_FRONT) facingName = "front";
                        else if (facing == CameraCharacteristics.LENS_FACING_EXTERNAL) facingName = "external";
                    }
                    o.put("facing", facingName);

                    Integer orient = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
                    o.put("orientation", orient == null ? 0 : ((orient % 360) + 360) % 360);

                    try {
                        StreamConfigurationMap map =
                                ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                        Size best = null;
                        if (map != null) {
                            Size[] yuv = map.getOutputSizes(ImageFormat.YUV_420_888);
                            Size[] jpg = map.getOutputSizes(ImageFormat.JPEG);
                            best = biggest(yuv);
                            if (best == null) best = biggest(jpg);
                        }
                        if (best != null) {
                            o.put("maxW", best.getWidth());
                            o.put("maxH", best.getHeight());
                        }
                    } catch (Throwable ignored) {
                    }

                    String label;
                    if ("external".equals(facingName)) {
                        label = extNo == 0 ? "USB 外接摄像头" : ("USB 外接摄像头 " + (extNo + 1));
                        extNo++;
                    } else if ("front".equals(facingName)) {
                        label = frontNo == 0 ? "前置摄像头" : ("前置摄像头 " + (frontNo + 1));
                        frontNo++;
                    } else if ("back".equals(facingName)) {
                        label = backNo == 0 ? "后置摄像头" : ("后置摄像头 " + (backNo + 1));
                        backNo++;
                    } else {
                        label = "摄像头 " + id;
                    }
                    o.put("label", label);
                    arr.put(o);
                } catch (Throwable e) {
                    DiagLog.log("枚举摄像头 " + id + " 失败：" + e);
                }
            }
        } catch (Throwable e) {
            DiagLog.log("枚举摄像头失败：" + e);
        }

        /* 末尾追两个「伪设备」：它们不是相机，是服务端的另外两种视频源，
           放进同一张下拉里，OBS 插件和网页端就自动多出这两项。
           值分别是 app（APP 播放输出）与 dvd（DVD 文件夹），服务端按 source 处理。 */
        try {
            JSONObject a = new JSONObject();
            a.put("id", "app");
            a.put("facing", "app");
            a.put("orientation", 0);
            a.put("maxW", 0);
            a.put("maxH", 0);
            a.put("label", "APP 播放输出（DVD）");
            arr.put(a);

            JSONObject d = new JSONObject();
            d.put("id", "dvd");
            d.put("facing", "dvd");
            d.put("orientation", 0);
            d.put("maxW", 0);
            d.put("maxH", 0);
            d.put("label", "DVD 视频（文件夹）");
            arr.put(d);

            /* 场景合成：把场景里挂的多路视频源（player / player#2 / player#3…）合成一路，
               以前只有 source=scene 才能用，下拉里没有入口，多轨等于看不见 */
            JSONObject sc = new JSONObject();
            sc.put("id", "scene");
            sc.put("facing", "scene");
            sc.put("orientation", 0);
            sc.put("maxW", 0);
            sc.put("maxH", 0);
            sc.put("label", "场景合成（多路视频）");
            arr.put(sc);
        } catch (Throwable ignored) {
        }
        return arr.toString();
    }

    private static Size biggest(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return null;
        Size best = sizes[0];
        for (Size s : sizes) {
            if ((long) s.getWidth() * s.getHeight()
                    > (long) best.getWidth() * best.getHeight()) best = s;
        }
        return best;
    }

    /** 该 camera id 是否为外接（USB）相机 */
    /** 设备上是否存在这颗相机 */
    public static boolean exists(Context ctx, int camId) {
        try {
            String[] ids = mgr(ctx).getCameraIdList();
            for (int i = 0; i < ids.length; i++)
                if (String.valueOf(camId).equals(ids[i])) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 硬件能不能前后同开：返回 getConcurrentCameraIds() 里含 2 颗以上相机的组合 */
    public static String concurrentJson(Context ctx) {
        StringBuilder sb = new StringBuilder("[");
        try {
            java.util.Set<java.util.Set<String>> sets = mgr(ctx).getConcurrentCameraIds();
            boolean first = true;
            for (java.util.Set<String> one : sets) {
                if (one == null || one.size() < 2) continue;
                if (!first) sb.append(',');
                first = false;
                sb.append('[');
                boolean f2 = true;
                for (String id : one) {
                    if (!f2) sb.append(',');
                    f2 = false;
                    sb.append('"').append(id).append('"');
                }
                sb.append(']');
            }
        } catch (Throwable t) {
            return "{\"error\":\"" + String.valueOf(t).replace('"', '\'') + "\"}";
        }
        sb.append(']');
        return sb.toString();
    }

    public static boolean isExternal(Context ctx, int camId) {
        try {
            CameraCharacteristics ch = mgr(ctx).getCameraCharacteristics(String.valueOf(camId));
            Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
            return facing != null && facing == CameraCharacteristics.LENS_FACING_EXTERNAL;
        } catch (Throwable e) {
            return false;
        }
    }
}
