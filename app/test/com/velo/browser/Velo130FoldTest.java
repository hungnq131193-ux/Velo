package com.velo.browser;

/** 1.3.0: foldables / tablets — sheet width, grid columns, two-column Settings. */
public class Velo130FoldTest {

    public static void main(String[] args) throws Exception {
        assert VeloScreen.columns(411) == 1 && VeloScreen.columns(600) == 2 && VeloScreen.columns(840) == 2
                && VeloScreen.columns(960) == 3 : "1 / 2 / 3 columns";
        assert VeloScreen.gridColumns(411, 2) == 2 && VeloScreen.gridColumns(700, 2) == 3
                && VeloScreen.gridColumns(1000, 2) == 4;
        assert VeloScreen.sheetWidthDp(411) == 411 : "phone: full width";
        assert VeloScreen.sheetWidthDp(840) == VeloScreen.SHEET_MAX_DP : "unfolded: capped";
        assert VeloSettingsActivity.settingsColumns(411) == 1 && VeloSettingsActivity.settingsColumns(700) == 1
                && VeloSettingsActivity.settingsColumns(830) == 2 : "two drawer columns when unfolded";
        String sheets = Velo129Test.src("VeloSheets.java");
        assert sheets.contains("VeloScreen.sheetWidthPx(") : "dialog sheets capped";
        String sheet = Velo129Test.src("VeloSheet.java");
        assert sheet.contains("VeloScreen.fitSheet(card)") && sheet.contains("onConfigurationChanged")
                : "VeloSheet capped + follows a fold";
        String menu = Velo129Test.src("SiteCardMenu.java");
        assert menu.contains(">= 480 ? 5 : 4") : "tool grid gets a 5th column on a wider sheet";
        String set = Velo129Test.src("VeloSettingsActivity.java");
        assert set.contains("layoutDrawers(false)") && set.contains("topInScroll(d)");
        System.out.println("Velo130FoldTest OK");
    }
}
