#!/usr/bin/env python3
"""Regenerate Lyra's original Android vector theme icons."""
import json
from pathlib import Path
import sys
from xml.sax.saxutils import quoteattr

BASE = Path(__file__).resolve().parents[1]
ANDROID = BASE / 'android/app/src/main'
APPROVED_ART = BASE / 'tests/fixtures/lyra_approved_option3.json'
DESIGNS = {
    # key: (Glossy linework, Futuristic linework, Android resource aliases)
    'songs': ('M6,6H15Q17,6 17,8V15Q17,18 14,18Q12,18 12,16Q12,14 17,14M6,10H12M6,14H9',
              'M5,5H15L18,8V16L16,18H12V15L14,13H17M5,9H12M5,13H9', 'ui_songs'),
    'style': ('M7,7Q12,4 17,7M6,12Q12,9 18,12M7,17Q12,14 17,17M10,6V8M14,10V13M10,15V18',
              'M5,7H19M5,12H19M5,17H19M8,5L10,7L8,9M15,10L17,12L15,14M8,15L10,17L8,19', 'ui_style'),
    'lyrics': ('M6,7Q8,5 10,7L12,9L14,7Q16,5 18,7V14Q18,16 16,16H14L12,18V16H8Q6,16 6,14ZM9,11H15M9,13H13',
               'M5,5H16L19,8V15H14L10,19V15H5ZM8,9H16M8,12H14', 'ui_lyrics'),
    'system': ('M12,5Q17,5 18,10Q19,16 15,18Q9,20 6,15Q3,10 8,7Q10,6 12,5ZM12,9A3,3 0,1 1,11.99,9Z',
               'M9,5H15L19,9V15L15,19H9L5,15V9ZM10,10H14V14H10Z', 'ui_system'),
    'view': ('M6,6H10Q11,6 11,7V10Q11,11 10,11H7Q6,11 6,10ZM14,7H18M14,10H18M6,15H10M14,15H18M6,18H10M14,18H18',
             'M5,5H10V10H5ZM14,5H19V10H14ZM5,14H10V19H5ZM14,14H19V19H14Z', 'ui_view'),
    'move': ('M12,5V19M5,12H19M9,8L12,5L15,8M9,16L12,19L15,16M8,9L5,12L8,15M16,9L19,12L16,15',
             'M12,5L15,8H9ZM12,19L9,16H15ZM5,12L8,9V15ZM19,12L16,15V9ZM12,11V13M11,12H13', 'ui_move'),
    'search': ('M15,15L18,18M16,10.5A5,5 0,1 1,6,10.5A5,5 0,1 1,16,10.5',
               'M8,5H13L16,8V13L13,16H8L5,13V8ZM15,15L19,19', 'ui_search'),
    'clock': ('M18.5,12A6.5,6.5 0,1 1,5.5,12A6.5,6.5 0,1 1,18.5,12M12,8V12L15,13',
              'M9,5H15L19,9V15L15,19H9L5,15V9ZM12,8V12H16', 'ui_clock'),
    'add': ('M12,6V18M6,12H18', 'M10,5H14V10H19V14H14V19H10V14H5V10H10Z', 'ui_add'),
    'archive': ('M6,9V16Q6,18 8,18H16Q18,18 18,16V9M6,6H18Q19,6 19,7V9H5V7Q5,6 6,6M10,12H14',
                'M5,5H19V9H5ZM6,10V19H18V10M10,12H14L12,15Z', 'ui_archive'),
    'refresh': ('M18,10A6,6 0,1 0,18,14M14,10H18V6',
                'M18,10L15,6H9L6,9V15L9,18H15L18,15M18,6V10H14', 'ic_refresh ui_refresh'),
    'lock': ('M8,10V8Q8,5 12,5Q16,5 16,8V10M8,10H16Q18,10 18,12V16Q18,19 16,19H8Q6,19 6,16V12Q6,10 8,10M12,13V16',
             'M6,10H18V19H6ZM8,10V7L10,5H14L16,7V10M12,13V16', 'ui_lock'),
    'delete': ('M7,9L8,17Q8,18 10,18H14Q16,18 16,17L17,9M5,8H19M9,8V6Q9,5 10,5H14Q15,5 15,6V8M11,11V15M13,11V15',
               'M5,8H19M9,8V5H15V8M7,10V17L9,19H15L17,17V10M10,12V16M14,12V16', 'ui_delete'),
    'select': ('M9,17H7Q6,17 6,16V7Q6,6 7,6H16Q17,6 17,7V9M10,13L13,16L18,10M10,18H17Q18,18 18,17V14',
               'M5,16V5H16M8,19H19V8M9,12L12,15L18,9', 'ui_select_all'),
    'back': ('M13,6L7,12L13,18M7,12H18', 'M11,5L5,12L11,19V15H19V9H11Z', 'ui_back'),
    'close': ('M7,7L17,17M17,7L7,17', 'M6,5L12,11L18,5M6,19L12,13L18,19', 'ui_close ic_close'),
    'results': ('M8,7H18M8,12H18M8,17H18M5,7H5.5M5,12H5.5M5,17H5.5',
                'M6,6H9V8H6ZM6,11H9V13H6ZM6,16H9V18H6ZM12,7H18M12,12H18M12,17H18', 'ic_list'),
    'more': ('M6,12H6.5M12,12H12.5M18,12H18.5', 'M5,11H8V13H5ZM11,11H14V13H11ZM17,11H20V13H17Z', 'ui_more'),
    'next': ('M7,6Q6,5 6,7V17Q6,19 7,18L15,13Q16,12 15,11ZM18,6V18',
             'M5,5L15,12L5,19ZM17,5H19V19H17Z', 'ui_next ic_next'),
    'prev': ('M17,6Q18,5 18,7V17Q18,19 17,18L9,13Q8,12 9,11ZM6,6V18',
             'M19,5L9,12L19,19ZM5,5H7V19H5Z', 'ui_previous ic_prev'),
    'pause': ('M9,6V18M15,6V18','M7,5H10V19H7ZM14,5H17V19H14Z', 'ui_pause ic_pause'),
    'play': ('M8,6Q7,5 7,7V17Q7,19 8,18L17,13Q18,12 17,11Z','M6,5L19,12L6,19Z', 'ui_play ic_play'),
    'edit': ('M5,15L14,6Q15,5 16,6L18,8Q19,9 18,10L9,19H5ZM12,8L16,12M5,16L8,19',
             'M4,16L15,5H17L20,8V10L9,21H4ZM13,7L18,12', 'ui_edit'),
    'note': ('M11,17V7L17,5V14M11,17C11,19 6,20 6,17C6,15 11,15 11,17ZM17,14C17,16 13,17 13,14C13,12 17,12 17,14Z',
             'M10,16V7L18,5V14L16,16H14V13H17M10,15H7L5,17V19H8L10,17', 'ic_note'),
}
# Glyph outlines use Glossy's rounded or Futuristic's angular alphabet, then
# each preset has its own original edge, stroke, spacing and secondary detail.
THEMES = {
    # role alphabet, stroke width, cap, join, outer detail
    'botanical': (0, 1.55, 'round', 'round', 'M3,14Q3,18 7,20Q7,15 3,14M21,10Q21,6 17,4Q17,9 21,10'),
    'chrome': (0, 2.05, 'round', 'round', 'M6,3H18Q21,3 21,6V18Q21,21 18,21H6Q3,21 3,18V6Q3,3 6,3Z'),
    'ink': (1, 2.15, 'square', 'bevel', 'M3,21H17M5,3H11'),
    'glass': (0, 1.75, 'round', 'round', 'M19.8,6A9.8,9.8 0,1 1,8,3'),
    'future': (1, 1.7, 'square', 'miter', 'M3,9V5L5,3H9M15,21H19L21,19V15'),
    'workflows': (1, 1.45, 'square', 'miter', 'M3,5V19M5,21H21M20,3H21V4H20Z'),
    'wallpaper': (0, 1.5, 'round', 'round', 'M4,16V18Q4,20 6,20H10M14,4H18Q20,4 20,6V8'),
}


# Distinct original in-app silhouettes on a 24 dp grid. The glass/botanical groups
# curve naturally; Workflow borrows narrow dashboard columns, not identical chrome.
ANDROID_MARKS = {
    'botanical': {
        'songs': 'M19,4C17,5 14,5 12,8V16C12,19 7,21 5,18C4,15 8,14 12,15M12,9C14,10 18,8 19,4Z',
        'style': 'M4,7C7,5 17,5 20,7M4,12C7,10 17,10 20,12M4,17C7,15 17,15 20,17M8,5C10,5 11,7 9,8M15,11C18,10 19,12 17,13M10,15C13,15 13,17 11,18',
        'lyrics': 'M12,19C12,14 10,10 6,6C3,8 4,13 7,15C9,17 10,16 12,17M12,17C14,12 16,11 20,10C21,13 18,17 14,18M8,9L11,14',
        'system': 'M12,5C15,5 15,8 15,8C19,6 21,10 17,12C21,14 19,18 15,16C15,21 9,21 9,16C5,18 3,14 7,12C3,10 5,6 9,8C9,6 10,5 12,5ZM13.8,12A1.8,1.8 0 1 1 10.2,12A1.8,1.8 0 1 1 13.8,12',
        'themes': 'M12,4C9,8 7,11 7,15A5,5 0 0 0 17,15C17,11 15,8 12,4ZM12,20V12M12,16L9,13M12,15L15,12',
        'palette': 'M17,5C11,3 4,7 4,13C4,18 8,20 11,20C15,20 11,15 16,15H18C21,15 22,8 17,5ZM9,9h0.1M14,8h0.1M7,13h0.1M17,11h0.1',
        'widget': 'M5,7C5,5 7,5 8,5H16C18,5 19,7 19,9V15C19,17 18,19 16,19H8C6,19 5,17 5,15ZM8,8C8,10 10,11 12,11C12,9 10,8 8,8ZM8,15C10,14 14,14 16,15',
        'contents': 'M5,7Q5,5 7,5H17Q19,5 19,7V17Q19,19 17,19H7Q5,19 5,17ZM8,8C8,10 9,11 11,11C11,9 10,8 8,8ZM13,9H16M8,15Q12,13 16,15',
        'setup': 'M5,18L12,11M10,8C10,5 13,4 15,5L13,7L15,9L18,7C19,10 17,13 14,13H12L7,19Q5,21 4,19Z',
        'display': 'M4,7Q4,5 6,5H18Q20,5 20,7V15Q20,17 18,17H6Q4,17 4,15ZM12,17V20M8,20H16M7,12Q8,10 10,10Q11,8 12,8Q15,8 16,12',
        'edit': 'M5,15L14,6Q15,5 16,6L18,8Q19,9 18,10L9,19H5ZM12,8L16,12M5,16L8,19',
    },
    'chrome': {
        'songs': 'M6,4H16L19,7V17Q19,20 16,20H7Q4,20 4,17V7Q4,4 6,4ZM7,8H13M7,12H9M13,16V10L16,9V14',
        'style': 'M6,5H18Q20,5 20,7V17Q20,19 18,19H6Q4,19 4,17V7Q4,5 6,5ZM8,8V16M12,8V16M16,8V16M6.5,10H9.5M10.5,14H13.5M14.5,11H17.5',
        'lyrics': 'M7,5H17Q19,5 19,7V15Q19,17 17,17H13L8,20V17H7Q5,17 5,15V7Q5,5 7,5ZM8,9H16M8,13H14',
        'system': 'M12,4C16.4,4 20,7.6 20,12C20,16.4 16.4,20 12,20C7.6,20 4,16.4 4,12C4,7.6 7.6,4 12,4ZM12,8A4,4 0 1 0 16,12M12,12L16,8M8,16L9,15',
        'themes': 'M4,7L12,4L20,7L12,10ZM4,12L12,15L20,12M4,17L12,20L20,17',
        'palette': 'M12,5A7,7 0 1 1 12,19A7,7 0 1 1 12,5M8,11H8.1M12,8H12.1M16,11H16.1M12,16H12.1',
        'widget': 'M6,5H18Q20,5 20,7V17Q20,19 18,19H6Q4,19 4,17V7Q4,5 6,5ZM7,8H17V16H7ZM10,13H14',
        'contents': 'M5,5H19V19H5ZM8,8H12V12H8ZM14,9H16M8,15H16',
        'setup': 'M12,4L19,8V16L12,20L5,16V8ZM12,8L16,10V14L12,16L8,14V10Z',
        'display': 'M4,5H20V16H4ZM7,8H17V13H7ZM12,16V19M7,20H17',
        'edit': 'M5,15L15,5L19,9L9,19H5ZM12,8L16,12M7,16L14,9',
    },
    'future': {
        'songs': 'M3,7H14L16,5H21V16L18,19H3ZM6,10H11M6,13H9M13,15V10L17,9V13L15,15Z',
        'style': 'M4,5H13L15,7H20V19H9L7,17H4ZM7,9H17M7,12H17M7,15H17M9,8V10M14,11V13M10,14V16',
        'lyrics': 'M3,6H17L20,9V16H14L10,20V16H3ZM7,9H14M7,12H17',
        'system': 'M8,4H16L20,8V16L16,20H8L4,16V8ZM8,10V8H10M14,16H16V14M10,10H14V14H10Z',
        'themes': 'M4,7L12,4L20,7L12,10ZM4,12L12,15L20,12M4,16L12,20L20,16M12,10V20',
        'palette': 'M7,4H17L20,7V17L17,20H7L4,17V7ZM7,7H11V11H7ZM13,13H17V17H13Z',
        'widget': 'M4,5H17L20,8V18H7L4,15ZM7,8V11M17,15H13M9,13H14',
        'contents': 'M4,5H17L20,8V19H4ZM7,8H11V12H7ZM14,9H17M7,15H17',
        'setup': 'M10,4H14L16,6H20V10L18,12L20,14V18H16L14,20H10L8,18H4V14L6,12L4,10V6H8ZM10,10H14V14H10Z',
        'display': 'M4,5H18L20,7V15L18,17H4ZM12,17V20M7,20H17M7,12L10,9L13,11L16,8',
        'edit': 'M4,16L15,5H18L20,7V10L9,21H4ZM12,8L17,13M4,16H7V20M16,17H20',
    },
    'glass': {
        'songs': 'M5,8Q5,5 8,5H16Q19,5 19,8V16Q19,19 16,19H8Q5,19 5,16ZM13,15V9L16,8M13,15C13,17 9,18 8,16C8,14 11,14 13,15',
        'style': 'M6,8H15M9,12H18M6,16H15M16,7Q18,7 18,8Q18,9 16,9M8,11Q6,11 6,12Q6,13 8,13M16,15Q18,15 18,16Q18,17 16,17',
        'lyrics': 'M7,6H17C19,6 20,8 20,10V14C20,16 18,17 16,17H13C11,19 9,20 8,20V17H7C5,17 4,15 4,13V10C4,8 5,6 7,6ZM8,10H16M8,13H14',
        'system': 'M12,5C16,5 19,8 19,12C19,16 16,19 12,19C8,19 5,16 5,12C5,8 8,5 12,5ZM12,9C14,9 15,10 15,12C15,14 14,15 12,15C10,15 9,14 9,12C9,10 10,9 12,9Z',
        'themes': 'M8,6H16Q19,6 19,9V12Q19,15 16,15H8Q5,15 5,12V9Q5,6 8,6ZM8,17Q9,19 12,19H16Q20,19 20,15',
        'palette': 'M4,13C4,7 8,5 12,5C16,5 20,7 20,11C20,14 17,15 15,15C12,15 15,19 11,19C7,19 4,17 4,13ZM8,12H8.1M11,9H11.1M15,9H15.1',
        'widget': 'M8,5H16Q19,5 19,8V16Q19,19 16,19H8Q5,19 5,16V8Q5,5 8,5ZM8,10H16M8,14H13',
        'contents': 'M7,7H17Q20,7 20,10V15Q20,18 17,18H7Q4,18 4,15V10Q4,7 7,7ZM7,10H11V14H7ZM13,11H17M13,14H16',
        'setup': 'M9,4H15Q17,4 17,6V8L20,10V14L17,16V18Q17,20 15,20H9Q7,20 7,18V16L4,14V10L7,8V6Q7,4 9,4ZM15,12A3,3 0 1 1 9,12A3,3 0 1 1 15,12',
        'display': 'M7,5H17Q20,5 20,8V13Q20,16 17,16H7Q4,16 4,13V8Q4,5 7,5ZM12,16V19M8,19H16',
        'edit': 'M5,15L14,6C15,5 16,5 17,6L19,8C20,9 20,10 19,11L10,20H5ZM12,8L17,13M7,16L13,10',
    },
    'workflows': {
        'songs': 'M4,5H20V19H4ZM8,5V19M11,9H16M11,12H13M15,16V12L18,11V15',
        'style': 'M4,5H20V19H4ZM8,5V19M11,9H17M11,12H17M11,15H17M13,8V10M16,11V13M14,14V16',
        'lyrics': 'M4,5H20V19H4ZM8,5V19M11,9H17M11,12H17M11,15H15',
        'system': 'M4,5H20V19H4ZM8,5V19M14,8L18,10V14L14,16L10,14V10ZM14,12H14.1',
        'themes': 'M4,5H20V19H4ZM8,5V19M11,8H17V13H11ZM11,15H15',
        'palette': 'M4,5H20V19H4ZM8,5V19M11,9H14V12H11ZM15,13H18V16H15Z',
        'widget': 'M4,5H20V19H4ZM8,5V19M11,8H17V15H11ZM13,17H15',
        'contents': 'M4,5H20V19H4ZM8,5V19M11,8H13V11H11ZM14,9H17M11,14H17M11,16H16',
        'setup': 'M4,5H20V19H4ZM8,5V19M11,8H17M11,12H17M11,16H17M12,8H12.1M15,12H15.1M13,16H13.1',
        'display': 'M4,5H20V19H4ZM8,5V19M11,8H17V14H11ZM14,14V17M12,17H16',
        'edit': 'M4,5H19V19H4ZM8,5V19M11,15L15,9H17V11L13,16H11',
    },
    'wallpaper': {
        'songs': 'M15,6L18,5V14M18,14C18,17 13,18 13,15C13,13 16,12 18,14M6,9H11M6,13H10M6,17H9',
        'style': 'M5,7H19M5,12H19M5,17H19M9,5V9M15,10V14M11,15V19',
        'lyrics': 'M6,6H18V16H12L9,19V16H6ZM9,10H15M9,13H14',
        'system': 'M12,5L17,8L19,13L15,18H9L5,13L7,8ZM12,9A3,3 0 1 1 12,15A3,3 0 1 1 12,9',
        'themes': 'M6,7L12,4L18,7L12,10ZM6,12L12,15L18,12M6,16L12,19L18,16',
        'palette': 'M5,14C5,8 10,5 14,6C18,7 20,11 18,14C16,16 12,13 12,17C12,20 5,18 5,14ZM9,11H9.1M13,9H13.1M16,11H16.1',
        'widget': 'M5,7H19V17H5ZM8,11H16M8,14H14',
        'contents': 'M5,6H19V18H5ZM8,9H12V13H8ZM14,10H16M8,15H16',
        'setup': 'M5,8H19M5,12H19M5,16H19M8,7V9M14,11V13M10,15V17',
        'display': 'M5,6H19V16H5ZM12,16V19M8,19H16M8,12L11,9L15,13',
        'edit': 'M5,16L15,6Q16,5 17,6L19,8Q20,9 19,10L9,20H5ZM13,8L17,12',
    },
}

# Ink is genuine pixel art (filled square cells), not a smooth outline with a border.
INK_PIXELS = {
    'songs': '...#####/......##/......##/......##/..######/.#######/.######./..####..',
    'style': '.##...../########/.##...../....##../########/....##../..##..../########/..##....',
    'lyrics': '########/#......#/#.####.#/#......#/#.###..#/#......#/###.####/..##..../..#.....',
    'system': '...##.../.######./.######./###..###/###..###/.######./.######./...##...',
    'themes': '...##.../..####../.######./########/..####../...##.../..####../...##...',
    'palette': '..####../.######./##.##.##/########/#.###.##/#######./####..../.##.....',
    'widget': '########/#......#/#.####.#/#......#/#.###..#/#......#/########',
    'contents': '########/#......#/#.##.#.#/#.##.#.#/#......#/#.####.#/#......#/########',
    'setup': '##..##../######../.####.../..###.../..####../....###./.....###/......##',
    'display': '########/#......#/#.##...#/#.#.##.#/#......#/########/...##.../.######.',
    'move': '...##.../..####../...##.../.#.##.#./########/.#.##.#./...##.../..####../...##...',
    'search': '.####.../##..##../#....#../#....#../##..##../.#####../.....##./......##',
    'clock': '..####../.#....#./#..#...#/#..#...#/#..##..#/#......#/.#....#./..####..',
    'add': '...##.../...##.../...##.../########/########/...##.../...##.../...##...',
    'archive': '########/########/#......#/#..##..#/#......#/#......#/########',
    'refresh': '..####../.######./##...###/##....##/##....../##....##/.######./..####..',
    'lock': '..####../.##..##./.##..##./########/########/###..###/###..###/########',
    'edit': '......##/.....###/....###./...###../..###.../.###..../.##...../##......',
}

# Additional destinations distinguish roles that formerly shared the same artwork.
ANDROID_DESTINATIONS = {
    'themes': ('style', 'ui_themes'),
    'palette': ('view', 'ui_palette'),
    'widget': ('view', 'ui_widget'),
    'contents': ('songs', 'ui_contents'),
    'setup': ('system', 'ui_setup'),
    'display': ('view', 'ui_display'),
}

LAUNCH_TILES = {
    # The Lyra mark is native art, never any borrowed portion of the design references.
    'botanical': ('#0A2A21', '#2E5C43', '#E8F5D1', 'M18 14H90Q102 14 102 28V84Q102 96 90 96H22Q7 96 7 82V34Q7 20 18 14Z',
                  'M21 72Q47 72 35 47Q15 47 21 72M84 40Q61 41 72 61Q91 58 84 40'),
    'chrome': ('#252832', '#ABB4C4', '#FFFFFF', 'M16 8H92Q100 8 100 16V92Q100 100 92 100H16Q8 100 8 92V16Q8 8 16 8Z',
               'M20 21H87M96 38V87M20 90H60M12 24V62'),
    'ink': ('#29241E', '#574C40', '#FFF0D2', 'M11 11H93L97 22V97H11Z',
            'M19 82L29 79M27 87H82M80 23L87 19'),
    'glass': ('#112741', '#477EB2', '#EFFBFF', 'M24 7H84Q101 7 101 24V84Q101 101 84 101H24Q7 101 7 84V24Q7 7 24 7Z',
              'M16 41Q19 18 47 16M68 89Q90 84 92 68'),
    'future': ('#14121C', '#544376', '#EED6FF', 'M16 6H102V92L92 102H6V16Z',
               'M18 35V20H37M71 88H87V72M74 23H86'),
    'workflows': ('#22262C', '#566372', '#E9EFF6', 'M12 10H93Q98 10 98 15V93Q98 98 93 98H15Q10 98 10 93V12Z',
                   'M24 23V81M30 91H84M76 24H87V35'),
    'wallpaper': ('#17152C', '#413A72', '#E9E1FF', 'M26 9H82Q99 9 99 26V82Q99 99 82 99H26Q9 99 9 82V26Q9 9 26 9Z',
                   'M17 31Q34 18 55 20M18 81Q42 61 64 78Q77 87 95 72'),
}


def update(path, content, checking):
    if checking:
        assert path.read_text(encoding='utf-8') == content, f'Out-of-date icon: {path}'
    else:
        path.write_text(content, encoding='utf-8')


def pixel_mark(rows):
    rows = rows.split('/')
    y = (24 - 2 * len(rows)) // 2
    x = (24 - 2 * max(map(len, rows))) // 2
    return ''.join(
        f'M{x + 2 * col},{y + 2 * row}h2v2h-2Z'
        for row, values in enumerate(rows)
        for col, value in enumerate(values)
        if value == '#'
    )


def stroke(path, width, alpha=1, cap='round', join='round'):
    return (f'    <path android:strokeColor="#FFFFFF" android:strokeAlpha="{alpha}"'
            f' android:strokeWidth="{width}" android:strokeLineCap="{cap}"'
            f' android:strokeLineJoin="{join}" android:pathData="{path}" />')


def fill(path, alpha=1):
    return f'    <path android:fillColor="#FFFFFF" android:fillAlpha="{alpha}" android:pathData="{path}" />'


def android_ink_layers(theme, key, path, width, caps, joints):
    # All foreground layers are tintable. Form, spacing and α distinguish the themes
    # even when the Android UI applies one selected Colors palette to all controls.
    if theme == 'ink':
        if key in INK_PIXELS:
            return [fill(pixel_mark(INK_PIXELS[key]))]
        return [stroke(path, 2.15, 1, 'square', 'bevel')]
    main = ANDROID_MARKS[theme].get(key, path)
    if theme == 'botanical':
        edge = 'M3,16C1,13 2,8 5,6M21,8C23,11 22,16 19,18'
        leaf = 'M2,18Q5,13 8,17Q5,21 2,18M22,6Q19,11 16,7Q19,3 22,6'
        return [fill(leaf, 0.26), stroke(edge, 0.7, 0.36), stroke(main, 1.65)]
    if theme == 'chrome':
        bezel = 'M5,2.8H19Q21.2,2.8 21.2,5V19Q21.2,21.2 19,21.2H5Q2.8,21.2 2.8,19V5Q2.8,2.8 5,2.8Z'
        light = 'M3.8,14V5.8Q3.8,3.8 5.8,3.8H15M20.2,11V18.4Q20.2,20.2 18.4,20.2H10'
        return [fill(bezel, 0.10), stroke(bezel, 0.65, 0.28), stroke(light, 0.90, 0.63),
                stroke(main, 1.75)]
    if theme == 'future':
        corners = 'M2.5,8V5L5,2.5H9M15,21.5H19L21.5,19V15M16,2.5H19M5,21.5H8'
        return [stroke(corners, 0.78, 0.60, 'square', 'miter'), stroke(main, 1.55, 1, 'square', 'miter')]
    if theme == 'glass':
        capsule = 'M7,2.7H17Q21.3,2.7 21.3,7V17Q21.3,21.3 17,21.3H7Q2.7,21.3 2.7,17V7Q2.7,2.7 7,2.7Z'
        reflections = 'M3.6,10V7Q3.6,3.6 7,3.6H12M20.4,14V17Q20.4,20.4 17,20.4H13'
        return [fill(capsule, 0.11), stroke(capsule, 0.64, 0.35),
                stroke(reflections, 1.1, 0.75), stroke(main, 1.75)]
    if theme == 'workflows':
        rail = 'M4,5H7.6V19H4Z' if key in ANDROID_MARKS[theme] else 'M3,5H4.8V19H3Z'
        return [fill(rail, 0.31), stroke(main, 1.28, 1, 'square', 'miter')]
    if theme == 'wallpaper':
        return [stroke(main, 3.05, 0.18), stroke(main, 1.48)]
    raise ValueError(theme)



def approved_ink_layers(pack, role):
    """Keep the approved Option 3 tile and its centered role glyph."""
    def element(tag, attributes):
        args = ' '.join(f'android:{name}={quoteattr(value)}' for name, value in attributes.items())
        return f'<{tag} {args}'
    lines = ['    ' + element('path', layer) + ' />' for layer in pack['frame']]
    lines.append('    ' + element('group', pack['group']) + '>')
    lines.append('        ' + element('path', dict(pack['mark'], pathData=pack['roles'][role])) + ' />')
    lines.append('    </group>')
    return lines


def main():
    flags = set(sys.argv[1:])
    assert flags <= {'--check', '--internal-only'}
    checking = '--check' in flags
    output = ANDROID / 'res/drawable'
    # Classic aliases preserve previous shapes while allowing in-app destinations
    # to have their own silhouettes in the alternate appearances.
    android_designs = dict(DESIGNS)
    for name, (fallback, alias) in ANDROID_DESTINATIONS.items():
        android_designs[name] = (*DESIGNS[fallback][:2], alias)
        classic = output / (DESIGNS[fallback][2].split()[0] + '.xml')
        update(output / (alias + '.xml'), classic.read_text(encoding='utf-8'), checking)
    approved = json.loads(APPROVED_ART.read_text(encoding='utf-8'))
    assert set(approved) == {'botanical', 'future'}
    assert all(set(pack['roles']) == set(android_designs) for pack in approved.values())
    for theme, (idx, width, caps, joints, _frame) in THEMES.items():
        mapping = []
        for key, design in android_designs.items():
            name = f'{theme}_{key}'
            for alias in design[2].split():
                mapping.append(f'        R.drawable.{alias} -> R.drawable.{name}')
            layers = (approved_ink_layers(approved[theme], key) if theme in approved
                      else android_ink_layers(theme, key, design[idx], width, caps, joints))
            paths = '\n'.join(layers)
            update(output / f'{name}.xml', f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by tests/generate_theme_icons.py -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp"
    android:viewportWidth="24" android:viewportHeight="24">
{paths}
</vector>
''', checking)
        function = '\n'.join(mapping)
        update(ANDROID / f'java/com/lyricswidget/app/{theme.title()}Icons.kt', f'''package com.lyricswidget.app

// Generated by tests/generate_theme_icons.py.
internal fun {theme}IconResource(original: Int): Int = when (original) {{
{function}
        else -> original
}}
''', checking)

    if '--internal-only' in flags:
        return
    for theme, (dark, light, ink, border, detail) in LAUNCH_TILES.items():
        # Preserve Lyra's lyre across every finish, not just an arbitrary theme pictogram.
        lyre = ('M35 35C23 45 35 57 54 57C73 57 85 45 73 35M54 57V78M43 78H65'
                if THEMES[theme][0] == 0 else 'M29 33L53 56L79 33M53 56V77M42 77H64')
        update(output / f'lyra_{theme}_icon.xml', f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by tests/generate_theme_icons.py -->
<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    <path android:strokeColor="{ink}" android:strokeWidth="2" android:pathData="{border}">
        <aapt:attr name="android:fillColor">
            <gradient android:type="linear" android:startX="0" android:startY="0"
                android:endX="108" android:endY="108" android:startColor="{light}" android:endColor="{dark}" />
        </aapt:attr>
    </path>
    <path android:strokeColor="{ink}" android:strokeAlpha="0.52" android:strokeWidth="2" android:pathData="{detail}" />
    <path android:strokeColor="{ink}" android:strokeWidth="5"
        android:strokeLineCap="{THEMES[theme][2]}" android:strokeLineJoin="{THEMES[theme][3]}" android:pathData="{lyre}" />
</vector>
''', checking)


if __name__ == '__main__':
    main()
