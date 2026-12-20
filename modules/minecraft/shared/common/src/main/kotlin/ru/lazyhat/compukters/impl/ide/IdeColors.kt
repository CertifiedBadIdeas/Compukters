/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ru.lazyhat.compukters.impl.ide

object IdeColors {
    // Islands Dark surfaces, interactions and syntax. Keep terminal palette values independent.
    const val CLEAR = 0
    const val TAB_BAR = 0xFF202228.toInt()
    const val FIELD = 0xFF16181D.toInt()
    const val DIALOG = 0xFF22252B.toInt()
    const val HOVER = 0xFF30343E.toInt()
    const val CONTROL_HOVER = 0xFF394150.toInt()
    const val PRIMARY = 0xFF375A92.toInt()
    const val PRIMARY_HOVER = 0xFF436BAA.toInt()
    const val DANGER = 0xFF703B43.toInt()
    const val DANGER_HOVER = 0xFF8A414D.toInt()
    const val RUN_HOVER = 0xFF297457.toInt()
    const val RUN_TEXT = 0xFFBCF9D8.toInt()
    const val EMPHASIS = 0xFFEAF1FF.toInt()
    const val TAB_KOTLIN = 0xFFC19AFC.toInt()
    const val TEXT_SELECTION = 0xFF354C71.toInt()
    const val SCROLLBAR = 0xFF454956.toInt()
    const val RUN = 0xFF225C48.toInt()
    const val ONLINE = 0xFF76D5AE.toInt()
    const val MODE = 0xFF34425D.toInt()
    const val DIM = 0x77060914
    const val PANEL = 0xFF141518.toInt()
    const val PANEL_ALT = 0xFF1E2025.toInt()
    const val EDITOR = 0xFF1B1D22.toInt()
    const val CURRENT_LINE = 0xFF23262D.toInt()
    const val CONTROL = 0xFF2B2E36.toInt()
    const val CONTROL_BORDER = 0xFF454956.toInt()
    const val WINDOW_BORDER = CONTROL_BORDER
    const val BORDER = 0xFF30333C.toInt()
    const val TEXT = 0xFFD2D7E1.toInt()
    const val EDITOR_TEXT = 0xFFCED4DF.toInt()
    const val MUTED = 0xFF989FAE.toInt()
    const val LINE_NUMBER = 0xFF748198.toInt()
    const val ACCENT = 0xFF82ACFF.toInt()
    const val COMPLETION_MATCH = 0xFFFFC66D.toInt()
    const val GIT_MODIFIED = 0xFF71A1FE.toInt()
    const val GIT_ADDED = 0xFF73B578.toInt()
    const val GIT_UNTRACKED = 0xFFC77D5B.toInt()
    const val GIT_DELETED = 0xFF9FA2A8.toInt()
    const val GIT_CONFLICT = 0xFFF57E84.toInt()
    const val COMPUTER = 0xFF71A1FE.toInt()
    const val DISABLED = 0xFF737C8D.toInt()
    const val SELECTION = 0xFF293B5A.toInt()
    const val SEARCH_MATCH = 0xFF54452B.toInt()
    const val WORD_OCCURRENCE = 0xFF303A4A.toInt()
    const val DROP_TARGET = 0x4D366ACF
    const val CARET = 0xFFADCAFF.toInt()
    const val ERROR = 0xFFFF8991.toInt()
    const val WARNING = 0xFFF5C27B.toInt()
    const val INFO = 0xFF82ACFF.toInt()
    const val KEYWORD = 0xFFF09465.toInt()
    const val STRING = 0xFF95BE79.toInt()
    const val BLOCK_ID = 0xFFFFABE4.toInt()
    const val RESOURCE_TAG = 0xFFFFD580.toInt()
    const val STRING_ESCAPE = KEYWORD
    const val NUMBER = 0xFF51C1BD.toInt()
    const val COMMENT = 0xFF8490A3.toInt()
    const val TYPE = 0xFFC6CFF2.toInt()
    const val PERIPHERAL_PROVIDER = 0xFF85C9CC.toInt()
    const val COMPLETION_PROVIDER = PERIPHERAL_PROVIDER
    const val TYPE_PARAMETER = 0xFF16BAAC.toInt()
    const val ANNOTATION = 0xFFB3AE60.toInt()
    const val FUNCTION = 0xFF68AFFF.toInt()
    const val PROPERTY = 0xFFC19AFC.toInt()
    const val COMPLETION_CALLABLE = 0xFFF57E84.toInt()
    const val COMPLETION_VARIABLE = 0xFFC77DBB.toInt()
    const val COMPLETION_CLASS = 0xFF56A8F5.toInt()
    const val COMPLETION_INTERFACE = 0xFF6AAB73.toInt()
    const val NAMED_ARGUMENT = 0xFFC77DBB.toInt()
    const val LOCAL_VARIABLE = 0xFFBCBEC4.toInt()
    const val MUTABLE_UNDERLINE = 0xFF84868C.toInt()
    const val HYPERLINK = 0xFF548AF7.toInt()
}
