"""Rebuild empty versioned Room seeds from reviewed SQL; no private data."""
from pathlib import Path
import argparse
import sqlite3
from contextlib import closing
import json

ASSETS = Path(__file__).resolve().parents[1] / 'app/src/main/assets/db'

def definition(connection):
    return connection.execute("SELECT type,name,sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' ORDER BY name").fetchall()

def verify_room_schema(connection, version):
    schema_file = ASSETS.parents[3] / f'schemas/dev.count.ledger.data.LedgerDatabase/{version}.json'
    schema = json.loads(schema_file.read_text(encoding='utf-8'))['database']
    for table in schema['entities']:
        name = table['tableName']
        columns = connection.execute(f'PRAGMA table_info({name})').fetchall()
        actual = {row[1]: (row[2], bool(row[3])) for row in columns}
        expected = {field['columnName']: (field['affinity'], field.get('notNull', False))
                    for field in table['fields']}
        assert actual == expected, (name, actual, expected)
        actual_key = [row[1] for row in sorted(columns, key=lambda row: row[5]) if row[5]]
        assert actual_key == table['primaryKey']['columnNames'], name
        # Preserve column order and grouping for composite references.
        foreign_keys = {}
        for key_id, seq, parent, child, target, update, delete, _ in connection.execute(
                f'PRAGMA foreign_key_list({name})'):
            foreign_keys.setdefault((key_id, parent, update, delete), []).append((seq, child, target))
        actual_foreign_keys = {(parent, tuple(c for _, c, _ in sorted(parts)),
                                tuple(t for _, _, t in sorted(parts)), update, delete)
                               for (_, parent, update, delete), parts in foreign_keys.items()}
        expected_foreign_keys = {(key['table'], tuple(key['columns']), tuple(key['referencedColumns']),
                                  key['onUpdate'], key['onDelete']) for key in table.get('foreignKeys', [])}
        assert actual_foreign_keys == expected_foreign_keys, name
        actual_indexes = {row[1]: bool(row[2]) for row in connection.execute(f'PRAGMA index_list({name})')}
        for index in table.get('indices', []):
            assert actual_indexes[index['name']] == index['unique'], name
            actual_columns = [row[2] for row in connection.execute(f"PRAGMA index_info({index['name']})")]
            assert actual_columns == index['columnNames'], name

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    for version in range(1, 17):
        sql = (ASSETS / 'p1.sql').read_text(encoding='utf-8')
        if version >= 2:
            sql += '\n' + (ASSETS / '1_2.sql').read_text(encoding='utf-8')
        if version >= 3:
            sql += '\n' + (ASSETS / '2_3.sql').read_text(encoding='utf-8')
        if version >= 4:
            sql += '\n' + (ASSETS / '3_4.sql').read_text(encoding='utf-8')
        if version >= 5:
            sql += '\n' + (ASSETS / '4_5.sql').read_text(encoding='utf-8')
        if version >= 6:
            sql += '\n' + (ASSETS / '5_6.sql').read_text(encoding='utf-8')
        if version >= 7:
            sql += '\n' + (ASSETS / '6_7.sql').read_text(encoding='utf-8')
        if version >= 8:
            sql += '\n' + (ASSETS / '7_8.sql').read_text(encoding='utf-8')
        if version >= 9:
            sql += '\n' + (ASSETS / '8_9.sql').read_text(encoding='utf-8')
        if version >= 10:
            sql += '\n' + (ASSETS / '9_10.sql').read_text(encoding='utf-8')
        if version >= 11:
            sql += '\n' + (ASSETS / '10_11.sql').read_text(encoding='utf-8')
        if version >= 12:
            sql += '\n' + (ASSETS / '11_12.sql').read_text(encoding='utf-8')
        if version >= 13:
            sql += '\n' + (ASSETS / '12_13.sql').read_text(encoding='utf-8')
        if version >= 14:
            sql += '\n' + (ASSETS / '13_14.sql').read_text(encoding='utf-8')
        if version >= 15:
            sql += '\n' + (ASSETS / '14_15.sql').read_text(encoding='utf-8')
        if version >= 16:
            sql += '\n' + (ASSETS / '15_16.sql').read_text(encoding='utf-8')
        if version >= 2:
            sql += f'\nPRAGMA user_version={version};'
        with closing(sqlite3.connect(':memory:')) as connection:
            connection.executescript(sql)
            connection.commit()
            assert not connection.execute('PRAGMA foreign_key_check').fetchall()
            expected = definition(connection)
            target = ASSETS / f'p{version}.db'
            if args.check:
                with closing(sqlite3.connect(f'file:{target.as_posix()}?mode=ro', uri=True)) as existing:
                    assert definition(existing) == expected, f'{target.name} differs from reviewed SQL'
                    assert existing.execute('PRAGMA user_version').fetchone()[0] == version
                    for (table,) in existing.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'"):
                        assert existing.execute(f'SELECT COUNT(*) FROM {table}').fetchone()[0] == 0
                    verify_room_schema(existing, version)
                    schema_file = ASSETS.parents[3] / f'schemas/dev.count.ledger.data.LedgerDatabase/{version}.json'
                    schema = json.loads(schema_file.read_text(encoding='utf-8'))['database']
                    for view in schema.get('views', []):
                        # Whitespace/quoting differ between SQLite and Room's generated SQL.
                        actual = existing.execute('SELECT sql FROM sqlite_master WHERE type=? AND name=?',
                                                  ('view', view['viewName'])).fetchone()[0]
                        normalize = lambda value: ''.join(value.replace('`', '').replace(';', '').split())
                        expected_view = view['createSql'].replace('${VIEW_NAME}', view['viewName'])
                        assert normalize(actual) == normalize(expected_view), view['viewName']
                print(f'Schema {version} SQL/seed/Room match; keys, indexes, views, guards and empty data verified.')
            else:
                if target.exists() and version < 16:
                    print(f'Preserved historical {target}')
                else:
                    if target.exists():
                        target.unlink()
                    with closing(sqlite3.connect(target)) as output:
                        connection.backup(output)
                    print(f'Created {target}')

if __name__ == '__main__':
    main()
