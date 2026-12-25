"""Build French pronunciation additions for Kokoro. Requires espeakng-loader 0.2.4.
Pass the bundled lexicon-us-en.txt, tokens.txt and the output path.
Street names adapted from Ville de Montréal, Géobase, CC BY 4.0.
https://donnees.montreal.ca/dataset/geobase
"""
import ctypes as c
import json
import re
import sys
import unicodedata
import urllib.request
from pathlib import Path
import espeakng_loader as loader

lib = loader.load_library()
lib.espeak_Initialize(2, 0, loader.get_data_path().encode(), 0)
if lib.espeak_SetVoiceByName(b'fr') != 0:
    raise RuntimeError('Missing French voice data')
lib.espeak_TextToPhonemes.restype = c.c_char_p
known = {row.split()[0] for row in Path(sys.argv[1]).read_text().splitlines() if row.split()}
tokens = {row[0] for row in Path(sys.argv[2]).read_text().splitlines() if row}
# Prefer local names over English homographs and language switches.
manual = {
    'mtljean':'ʒˈɑ̃', 'mtlsaint':'sˈɛ̃', 'mtlpie':'pˈi', 'mtldame':'dˈam',
    'mtlest':'ˈɛst', 'mtljacques':'ʒˈak', 'mtllaurent':'loʁˈɑ̃',
    'mtlmontreal':'mɔ̃ʁeˈal', 'mtlquebec':'kebˈɛk',
    'sherbrooke':'ʃˈɜɹbɹʊk', 'jarry':'ʒaʁˈi', 'pierrefonds':'pjɛʁfˈɔ̃',
    'rene':'ʁənˈe', 'levesque':'levˈɛsk', 'maisonneuve':'mɛzɔnˈøv',
    'sainte':'sˈɛ̃t', 'catherine':'katʁˈin', 'decarie':'dekaʁˈi',
    'mtltalon':'talˈɔ̃', 'mtlnotre':'nˈɔtʁ', 'mtlneiges':'nˈɛʒ',
    'ouest':'wˈɛst', 'nord':'nˈɔʁ', 'sud':'sˈyd', 'des':'de', 'du':'dy',
    'de':'də', 'le':'lə', 'les':'le', 'mtlneuf':'nˈœf', 'mtlchamplain':'ʃɑ̃plˈɛ̃',
    'aylmer':'ˈAlməɹ', 'lasalle':'lasˈal',
    # Used only when the text around them is French: the bundled lexicon has the English word.
    'mtlguy':'ɡˈi', 'mtlroy':'ʁwˈa', 'mtlrang':'ʁˈɑ̃', 'mtlpins':'pˈɛ̃', 'mtlsources':'sˈuʁs', 'mtlprairies':'pʁɛʁˈi',
    'mtlvertu':'vɛʁtˈy', 'mtlrachel':'ʁaʃˈɛl', 'mtlcharles':'ʃˈaʁl', 'mtlmartin':'maʁtˈɛ̃', 'mtljoseph':'ʒozˈɛf',
    'mtldenis':'dənˈi', 'mtlpierre':'pjˈɛʁ', 'mtlrobert':'ʁɔbˈɛʁ', 'mtlroyal':'ʁwajˈal', 'mtlbernard':'bɛʁnˈaʁ',
    'mtlpointe':'pwˈɛ̃t', 'mtltrembles':'tʁˈɑ̃bl', 'mtlverdun':'vɛʁdˈœ̃', 'mtlcentre':'sˈɑ̃tʁ', 'mtlfort':'fˈɔʁ',
    'mtlgrand':'ɡʁˈɑ̃', 'mtlcouture':'kutˈyʁ', 'mtlforget':'fɔʁʒˈɛ', 'mtlcoin':'kwˈɛ̃', 'mtlgermain':'ʒɛʁmˈɛ̃',
    'mtlclaude':'klˈod', 'mtlracette':'ʁasˈɛt', 'mtlperron':'pɛʁˈɔ̃', 'mtlvincent':'vɛ̃sˈɑ̃', 'mtlbeaumont':'bomˈɔ̃',
    'mtlcharon':'ʃaʁˈɔ̃', 'mtlfortin':'fɔʁtˈɛ̃', 'mtlchevalier':'ʃəvaljˈe', 'mtlboyer':'bwajˈe',
    'mtllambert':'lɑ̃bˈɛʁ', 'mtlrichard':'ʁiʃˈaʁ', 'mtlgascon':'ɡaskˈɔ̃', 'mtlsoleil':'sɔlˈɛj', 'mtlvital':'vitˈal',
    'mtlcommune':'kɔmˈyn', 'mtlbellevue':'bɛlvˈy', 'mtlarts':'ˈaʁ', 'mtlsimon':'simˈɔ̃', 'mtlthomas':'tɔmˈa',
    'mtlgabriel':'ɡabʁijˈɛl', 'mtlconstant':'kɔ̃stˈɑ̃', 'mtlmonseigneur':'mɔ̃sɛɲˈœʁ',
    # English words the bundled lexicon lacks. The engine skips an unknown word without a sound.
    'minutes':'mˈɪnəts', 'recalculated':'ɹikˈælkjəlˌAɾᵻd', 'recovered':'ɹəkˈʌvəɹd', 'gps':'ʤˌipˌiˈɛs',
    'mtla':'ə', 'mtlthe':'ðə', 'airports':'ˈɛɹpˌɔɹts', 'animals':'ˈænəmᵊlz',
    'hospitals':'hˈɑspˌɪɾᵊlz', 'markets':'mˈɑɹkəts', 'offices':'ˈɔfəsᵻz', 'pharmacies':'fˈɑɹməsiz',
    'platforms':'plˈætfˌɔɹmz', 'residences':'ɹˈɛzədᵊnsᵻz', 'restaurants':'ɹˈɛstəɹənts', 'students':'stˈudᵊnts',
    'terminals':'tˈɜɹmənəlz',
    'ikea':'Ikˈiə', 'costco':'kˈɔstkO', 'uqam':'ykˈam', 'kahnawake':'ɡˌɑnəwˈɑɡi',
    'rimouski':'ʁimuskˈi', 'kelowna':'kəlˈOnə',
}
# One character for each phoneme, for WordSounds.kt, which spells unknown words with them. Same order as its SOUNDS.
manual.update({chr(0x4e00 + i): sound for i, sound in enumerate(
    'ˈˌaeiouyɑæɔɛəɪʊʌɜøœAIOWYᵊᵻ\u0303bdfhjklmnpstvwzɡŋɹɾʁʃʒʤʧðθ')})
def roads():
    url = 'https://donnees.montreal.ca/api/3/action/datastore_search?resource_id=cdf491fa-bf3d-4eb1-8692-c9aa1df462cd&fields=ODONYME&limit=10000&offset='
    offset = 0
    while True:
        page = json.load(urllib.request.urlopen(url + str(offset)))['result']
        for row in page['records']:
            yield row['ODONYME'] or ''
        offset += len(page['records'])
        if offset >= page['total'] or not page['records']:
            break

names = Path(sys.argv[4]).read_text().splitlines() if len(sys.argv)>4 else roads()
entries = dict(manual)
for name in sorted(set(names)):
    for word in re.findall(r"[^\W\d_]+", name.lower()):
        key = unicodedata.normalize('NFD',word.replace('œ','oe').replace('æ','ae')).encode('ascii','ignore').decode()
        if not key or key in known or key in entries:
            continue
        ptr = c.c_char_p(word.encode())
        phones = lib.espeak_TextToPhonemes(c.byref(ptr),1,2).decode()
        phones = re.sub(r'\([^)]*\)', '', phones).replace('dʒ','ʤ').replace('tʃ','ʧ')
        entries[key] = phones
with Path(sys.argv[3]).open('w') as output:
    for word, phones in sorted(entries.items()):
        seq = [p for p in phones if p in tokens and p != ' ']
        if seq and word not in known:
            print(word, *seq, file=output)
