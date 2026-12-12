"""Carry accounts from a previous Memento world into an updated world.

Memento keeps logins in Saves/Accounts/accounts.xml and loads them after the
world (Accounts.Load). Every <account> is read in document order and, for
usernames that differ only in letter case, the last one wins. Each account
lists its characters by serial, and Account.LoadMobiles attaches whichever
mobile has that serial in the loaded world. Serials restart in every world, so
a previous world's character list must never reach an updated world: it could
hand a player an unrelated mobile from the new world.

Preserved accounts keep their login, access level, flags, dates, comments and
tags. Their characters stay with the previous world, which is backed up before
the update. An account that the updated world also defines (such as Admin)
keeps the updated world's characters with the previous login details.
"""
from copy import deepcopy
import re
import xml.etree.ElementTree as ET

ACCOUNTS = 'Saves/Accounts/accounts.xml'
LIMIT = 32*1024*1024
DECLARATION = '<?xml version="1.0" encoding="utf-8" standalone="yes"?>\n'


def username(account):
    # Utility.GetText(node["username"], "empty") returns the element's inner text.
    element = account.find('username')
    return 'empty' if element is None else ''.join(element.itertext())


def key(name):
    # Memento's account table uses StringComparer.OrdinalIgnoreCase.
    return ''.join(c.upper() if len(c.upper()) == 1 else c for c in name)


def read(data, label):
    """Return {key: account element} in Memento's load order, last duplicate winning."""
    if len(data) > LIMIT:
        raise ValueError(label+' accounts are larger than 32 MB and were not read.')
    if re.search(rb'<!(DOCTYPE|ENTITY)', data, re.IGNORECASE):
        raise ValueError(label+' accounts contain a document type declaration and were not read.')
    try:
        root = ET.fromstring(data)
    except ET.ParseError as error:
        raise ValueError(label+' accounts could not be read ('+str(error)+').') from None
    if root.tag != 'accounts':
        raise ValueError(label+' accounts file does not contain an <accounts> list.')
    accounts = {}
    for account in root.iter('account'):
        name = key(username(account))
        accounts.pop(name, None)
        accounts[name] = account
    return accounts


def without_characters(account):
    copy = deepcopy(account)
    position = None
    for index, child in reversed(list(enumerate(copy))):
        if child.tag == 'chars':
            copy.remove(child)
            position = index
    return copy, position


def merge(previous, updated):
    """Merge previous-world accounts into the updated world's accounts.

    previous and updated are the raw accounts.xml bytes; either may be None when
    that world has no accounts file. Returns (bytes, summary)."""
    kept = read(previous, 'Previous world') if previous is not None else {}
    base = read(updated, 'Updated world') if updated is not None else {}
    merged = {name: deepcopy(account) for name, account in base.items()}
    carried = []
    for name, account in kept.items():
        copy, position = without_characters(account)
        characters = base[name].find('chars') if name in base else None
        if characters is not None:
            copy.insert(len(copy) if position is None else position, deepcopy(characters))
        merged[name] = copy
        carried.append(username(account))
    root = ET.Element('accounts', {'count': str(len(merged))})
    root.extend(merged.values())
    ET.indent(root, space='\t')
    data = (DECLARATION+ET.tostring(root, encoding='unicode')).encode('utf-8')
    read(data, 'Merged')
    return data, {'kept': len(carried), 'kept_names': carried, 'updated_world_accounts': len(base), 'accounts': len(merged)}
