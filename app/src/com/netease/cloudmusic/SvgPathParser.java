package com.netease.cloudmusic;

import java.util.ArrayList;
import java.util.List;

/**
 * Full W3C SVG 1.1 pathData parser handling M/m, L/l, H/h, V/v, C/c, S/s, Q/q, T/t, A/a, Z/z.
 * Normalizes all segments into absolute M, L, C, Q, Z commands for razor-sharp Android Canvas Paths.
 */
public final class SvgPathParser {

    public static final class Cmd {
        public final char type; // 'M', 'L', 'C', 'Q', 'Z'
        public final float[] args;

        public Cmd(char type, float... args) {
            this.type = type;
            this.args = args;
        }
    }

    private SvgPathParser() {
    }

    public static List<Cmd> parse(String d) {
        List<Cmd> out = new ArrayList<Cmd>();
        if (d == null || d.isEmpty()) {
            return out;
        }
        int n = d.length();
        int i = 0;
        char cmd = 0;
        float cx = 0f, cy = 0f;
        float sx = 0f, sy = 0f;
        float prevCtrlX = 0f, prevCtrlY = 0f;
        char prevCmd = 0;
        float[] buf = new float[8];

        while (i < n) {
            while (i < n && isSep(d.charAt(i))) {
                i++;
            }
            if (i >= n) {
                break;
            }
            char ch = d.charAt(i);
            if (isCmdChar(ch)) {
                cmd = ch;
                i++;
            } else if (cmd == 0) {
                break;
            }

            if (cmd == 'Z' || cmd == 'z') {
                out.add(new Cmd('Z'));
                cx = sx;
                cy = sy;
                prevCmd = 'Z';
                cmd = 0;
                continue;
            }

            int arity = arityOf(cmd);
            if (arity == 0) {
                i++;
                continue;
            }
            boolean isArc = (cmd == 'A' || cmd == 'a');
            boolean parsedAny = false;
            while (true) {
                while (i < n && isSep(d.charAt(i))) {
                    i++;
                }
                if (i >= n || isCmdChar(d.charAt(i))) {
                    break;
                }
                int got = 0;
                for (int k = 0; k < arity; k++) {
                    while (i < n && isSep(d.charAt(i))) {
                        i++;
                    }
                    if (isArc && (k == 3 || k == 4)) {
                        if (i < n && (d.charAt(i) == '0' || d.charAt(i) == '1')) {
                            buf[k] = (d.charAt(i) == '1') ? 1f : 0f;
                            i++;
                            got++;
                            continue;
                        }
                        break;
                    }
                    int next = readFloatEnd(d, i, n);
                    if (next <= i) {
                        break;
                    }
                    buf[k] = Float.parseFloat(d.substring(i, next));
                    i = next;
                    got++;
                }
                if (got < arity) {
                    break;
                }
                parsedAny = true;
                char executedCmd = cmd;
                switch (cmd) {
                    case 'M':
                        cx = buf[0];
                        cy = buf[1];
                        sx = cx;
                        sy = cy;
                        out.add(new Cmd('M', cx, cy));
                        cmd = 'L';
                        break;
                    case 'm':
                        cx += buf[0];
                        cy += buf[1];
                        sx = cx;
                        sy = cy;
                        out.add(new Cmd('M', cx, cy));
                        cmd = 'l';
                        break;
                    case 'L':
                        cx = buf[0];
                        cy = buf[1];
                        out.add(new Cmd('L', cx, cy));
                        break;
                    case 'l':
                        cx += buf[0];
                        cy += buf[1];
                        out.add(new Cmd('L', cx, cy));
                        break;
                    case 'H':
                        cx = buf[0];
                        out.add(new Cmd('L', cx, cy));
                        break;
                    case 'h':
                        cx += buf[0];
                        out.add(new Cmd('L', cx, cy));
                        break;
                    case 'V':
                        cy = buf[0];
                        out.add(new Cmd('L', cx, cy));
                        break;
                    case 'v':
                        cy += buf[0];
                        out.add(new Cmd('L', cx, cy));
                        break;
                    case 'C':
                        prevCtrlX = buf[2];
                        prevCtrlY = buf[3];
                        cx = buf[4];
                        cy = buf[5];
                        out.add(new Cmd('C', buf[0], buf[1], prevCtrlX, prevCtrlY, cx, cy));
                        break;
                    case 'c': {
                        float x1 = cx + buf[0];
                        float y1 = cy + buf[1];
                        float x2 = cx + buf[2];
                        float y2 = cy + buf[3];
                        cx += buf[4];
                        cy += buf[5];
                        prevCtrlX = x2;
                        prevCtrlY = y2;
                        out.add(new Cmd('C', x1, y1, x2, y2, cx, cy));
                        break;
                    }
                    case 'S': {
                        float rx = isCubicCmd(prevCmd) ? (2f * cx - prevCtrlX) : cx;
                        float ry = isCubicCmd(prevCmd) ? (2f * cy - prevCtrlY) : cy;
                        prevCtrlX = buf[0];
                        prevCtrlY = buf[1];
                        cx = buf[2];
                        cy = buf[3];
                        out.add(new Cmd('C', rx, ry, prevCtrlX, prevCtrlY, cx, cy));
                        break;
                    }
                    case 's': {
                        float rx = isCubicCmd(prevCmd) ? (2f * cx - prevCtrlX) : cx;
                        float ry = isCubicCmd(prevCmd) ? (2f * cy - prevCtrlY) : cy;
                        float x2 = cx + buf[0];
                        float y2 = cy + buf[1];
                        cx += buf[2];
                        cy += buf[3];
                        prevCtrlX = x2;
                        prevCtrlY = y2;
                        out.add(new Cmd('C', rx, ry, x2, y2, cx, cy));
                        break;
                    }
                    case 'Q':
                        prevCtrlX = buf[0];
                        prevCtrlY = buf[1];
                        cx = buf[2];
                        cy = buf[3];
                        out.add(new Cmd('Q', prevCtrlX, prevCtrlY, cx, cy));
                        break;
                    case 'q': {
                        float x1 = cx + buf[0];
                        float y1 = cy + buf[1];
                        cx += buf[2];
                        cy += buf[3];
                        prevCtrlX = x1;
                        prevCtrlY = y1;
                        out.add(new Cmd('Q', x1, y1, cx, cy));
                        break;
                    }
                    case 'T': {
                        float qx = isQuadCmd(prevCmd) ? (2f * cx - prevCtrlX) : cx;
                        float qy = isQuadCmd(prevCmd) ? (2f * cy - prevCtrlY) : cy;
                        prevCtrlX = qx;
                        prevCtrlY = qy;
                        cx = buf[0];
                        cy = buf[1];
                        out.add(new Cmd('Q', qx, qy, cx, cy));
                        break;
                    }
                    case 't': {
                        float qx = isQuadCmd(prevCmd) ? (2f * cx - prevCtrlX) : cx;
                        float qy = isQuadCmd(prevCmd) ? (2f * cy - prevCtrlY) : cy;
                        prevCtrlX = qx;
                        prevCtrlY = qy;
                        cx += buf[0];
                        cy += buf[1];
                        out.add(new Cmd('Q', qx, qy, cx, cy));
                        break;
                    }
                    case 'A':
                    case 'a': {
                        float nx = (cmd == 'a') ? (cx + buf[5]) : buf[5];
                        float ny = (cmd == 'a') ? (cy + buf[6]) : buf[6];
                        arcToBeziers(out, cx, cy, buf[0], buf[1], buf[2],
                                buf[3] != 0f, buf[4] != 0f, nx, ny);
                        cx = nx;
                        cy = ny;
                        break;
                    }
                    default:
                        break;
                }
                prevCmd = executedCmd;
            }
            if (!parsedAny) {
                i++;
            }
        }
        return out;
    }

    /**
     * W3C SVG 1.1 Appendix F.6.5 & F.6.6 elliptical arc to cubic Bezier conversion.
     */
    private static void arcToBeziers(List<Cmd> out, float x1, float y1, float rawRx, float rawRy,
                                     float phiDeg, boolean largeArc, boolean sweep, float x2, float y2) {
        if (x1 == x2 && y1 == y2) {
            return;
        }
        double rx = Math.abs(rawRx);
        double ry = Math.abs(rawRy);
        if (rx < 1e-6 || ry < 1e-6) {
            out.add(new Cmd('L', x2, y2));
            return;
        }

        double phi = Math.toRadians(phiDeg % 360.0);
        double cosPhi = Math.cos(phi);
        double sinPhi = Math.sin(phi);

        double dx2 = (x1 - x2) / 2.0;
        double dy2 = (y1 - y2) / 2.0;
        double x1p = cosPhi * dx2 + sinPhi * dy2;
        double y1p = -sinPhi * dx2 + cosPhi * dy2;

        double rxSq = rx * rx;
        double rySq = ry * ry;
        double x1pSq = x1p * x1p;
        double y1pSq = y1p * y1p;

        double lambda = (x1pSq / rxSq) + (y1pSq / rySq);
        if (lambda > 1.0) {
            double scale = Math.sqrt(lambda);
            rx *= scale;
            ry *= scale;
            rxSq = rx * rx;
            rySq = ry * ry;
        }

        double sign = (largeArc == sweep) ? -1.0 : 1.0;
        double num = Math.max(0.0, rxSq * rySq - rxSq * y1pSq - rySq * x1pSq);
        double den = rxSq * y1pSq + rySq * x1pSq;
        double coef = sign * (den > 1e-12 ? Math.sqrt(num / den) : 0.0);

        double cxp = coef * ((rx * y1p) / ry);
        double cyp = coef * (-(ry * x1p) / rx);

        double centerX = cosPhi * cxp - sinPhi * cyp + (x1 + x2) / 2.0;
        double centerY = sinPhi * cxp + cosPhi * cyp + (y1 + y2) / 2.0;

        double ux = (x1p - cxp) / rx;
        double uy = (y1p - cyp) / ry;
        double vx = (-x1p - cxp) / rx;
        double vy = (-y1p - cyp) / ry;

        double theta1 = vecAngle(1.0, 0.0, ux, uy);
        double dTheta = vecAngle(ux, uy, vx, vy);
        if (!sweep && dTheta > 0) {
            dTheta -= 2.0 * Math.PI;
        } else if (sweep && dTheta < 0) {
            dTheta += 2.0 * Math.PI;
        }

        int segments = Math.max(1, (int) Math.ceil(Math.abs(dTheta) / (Math.PI / 2.0)));
        double delta = dTheta / segments;
        double alpha = (4.0 / 3.0) * Math.tan(delta / 4.0);

        for (int s = 0; s < segments; s++) {
            double t1 = theta1 + s * delta;
            double t2 = t1 + delta;
            double cos1 = Math.cos(t1);
            double sin1 = Math.sin(t1);
            double cos2 = Math.cos(t2);
            double sin2 = Math.sin(t2);

            double e1x = cos1 - alpha * sin1;
            double e1y = sin1 + alpha * cos1;
            double e2x = cos2 + alpha * sin2;
            double e2y = sin2 - alpha * cos2;

            float c1x = (float) (centerX + cosPhi * rx * e1x - sinPhi * ry * e1y);
            float c1y = (float) (centerY + sinPhi * rx * e1x + cosPhi * ry * e1y);
            float c2x = (float) (centerX + cosPhi * rx * e2x - sinPhi * ry * e2y);
            float c2y = (float) (centerY + sinPhi * rx * e2x + cosPhi * ry * e2y);
            float ex = (s == segments - 1) ? x2 : (float) (centerX + cosPhi * rx * cos2 - sinPhi * ry * sin2);
            float ey = (s == segments - 1) ? y2 : (float) (centerY + sinPhi * rx * cos2 + cosPhi * ry * sin2);

            out.add(new Cmd('C', c1x, c1y, c2x, c2y, ex, ey));
        }
    }

    private static double vecAngle(double ux, double uy, double vx, double vy) {
        return Math.atan2(ux * vy - uy * vx, ux * vx + uy * vy);
    }

    private static boolean isCubicCmd(char c) {
        return c == 'C' || c == 'c' || c == 'S' || c == 's';
    }

    private static boolean isQuadCmd(char c) {
        return c == 'Q' || c == 'q' || c == 'T' || c == 't';
    }

    private static boolean isSep(char c) {
        return c == ' ' || c == ',' || c == '\t' || c == '\n' || c == '\r';
    }

    private static boolean isCmdChar(char c) {
        switch (c) {
            case 'M': case 'm':
            case 'L': case 'l':
            case 'H': case 'h':
            case 'V': case 'v':
            case 'C': case 'c':
            case 'S': case 's':
            case 'Q': case 'q':
            case 'T': case 't':
            case 'A': case 'a':
            case 'Z': case 'z':
                return true;
            default:
                return false;
        }
    }

    private static int arityOf(char c) {
        switch (c) {
            case 'H': case 'h': case 'V': case 'v': return 1;
            case 'M': case 'm': case 'L': case 'l': case 'T': case 't': return 2;
            case 'S': case 's': case 'Q': case 'q': return 4;
            case 'C': case 'c': return 6;
            case 'A': case 'a': return 7;
            default: return 0;
        }
    }

    private static int readFloatEnd(String s, int start, int n) {
        int i = start;
        if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
            i++;
        }
        boolean hasDot = false;
        boolean hasDigit = false;
        while (i < n) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                hasDigit = true;
                i++;
            } else if (c == '.' && !hasDot) {
                hasDot = true;
                i++;
            } else if ((c == 'e' || c == 'E') && hasDigit) {
                i++;
                if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
                    i++;
                }
            } else {
                break;
            }
        }
        return hasDigit ? i : start;
    }
}
