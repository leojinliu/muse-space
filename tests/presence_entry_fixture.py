"""Synthetic DEX/JVM fixtures for the diagnostic entry probe; no guest code runs."""
import struct
import re
from pathlib import Path


def dex_fixture(with_strings=True):
    entry = 'LX/7Ub;'
    host = 'Lcom/facebook/aura/gateway/HatchGatewayConnection$GatewayConnectionEngineHost;'
    obj = 'Ljava/lang/Object;'
    # Class/name lookalikes, type-only references, late calls and return-only
    # overloads must not change which exact method owners qualify.
    methods = [(entry, '<init>', 'V'), (entry, 'invoke', obj),
               (entry, 'invoke', 'V'), (host, 'A05', 'V'),
               ('LX/Other;', 'invoke', obj), ('LX/Other;', 'A05', 'V'),
               ('Ljava/lang/String;', 'valueOf', obj), ('Lkotlin/Helper;', 'call', 'V'),
               ('LX/Caller;', 'create', 'V'), ('LX/Caller;', 'call', 'V'),
               ('LX/Caller;', 'late', 'V'), ('LX/Caller;', 'typeOnly', 'V'),
               ('Ltop/niunaijun/Host;', 'call', 'V')]
    fields = [('LX/6yp;', name, 'Z') for name in ('A00', 'A02', 'A03', 'A04', 'A07')] if with_strings else []
    literals = ['presence_surface', 'entry_ready', 'token=fixture', 'a@b.example'] if with_strings else []

    def bodies(invoke, constant, ti):
        constants = sum((constant(value, i % 2 != 0) for i, value in enumerate(literals)), [])
        entry_code = sum(([0x55, i] for i in range(len(fields))), []) + constants + invoke(6) + invoke(7)
        return {1: entry_code, 2: invoke(7), 3: invoke(6) + invoke(7),
                4: invoke(6), 5: invoke(7), 8: invoke(0, 0x70),
                9: invoke(1, 0x6e) + invoke(2, 0x74),
                10: invoke(6) * 65 + invoke(0, 0x76) + invoke(1, 0x74),
                11: [0x22, ti[entry]], 12: invoke(0, 0x70)}

    return build_dex([(owner, name, result, ()) for owner, name, result in methods],
                     fields, literals, bodies)


def build_dex(methods, fields, literals, make_bodies, field_groups=None, defined_owners=None,
              parents=None, virtual_methods=None, method_access=None, code_inputs=None):
    obj = 'Ljava/lang/Object;'
    types = sorted({owner for owner, _, _, _ in methods} | {obj} | set((parents or {}).values()) |
                   {result for _, _, result, _ in methods} |
                   {param for _, _, _, params in methods for param in params} |
                   {value for owner, _, result in fields for value in (owner, result)})
    protos = list(dict.fromkeys((result, params) for _, _, result, params in methods))
    shorty = lambda result, params: ''.join('L' if t.startswith('[') else t[0] for t in (result, *params))
    strings = sorted(set(types + [name for _, name, _, _ in methods] + literals +
                         [name for _, name, _ in fields] + [shorty(*p) for p in protos]))
    si = {s: i for i, s in enumerate(strings)}
    ti = {t: i for i, t in enumerate(types)}
    classes = list(dict.fromkeys(owner for owner, _, _, _ in methods))
    if defined_owners is not None:
        classes = [owner for owner in classes if owner in defined_owners]
    data = bytearray(112)
    data[:8] = b'dex\n035\0'

    def u32(offset, value):
        struct.pack_into('<I', data, offset, value)

    def align():
        data.extend(b'\0' * (-len(data) % 4))

    def table(header, count, width):
        if count == 0:
            return 0
        align()
        offset = len(data)
        data.extend(b'\0' * (count * width))
        u32(header, count)
        u32(header + 4, offset)
        return offset

    def uleb(value):
        result = bytearray()
        while value >= 128:
            result.append((value & 127) | 128)
            value >>= 7
        return result + bytes([value])

    string_table = table(56, len(strings), 4)
    type_table = table(64, len(types), 4)
    proto_table = table(72, len(protos), 12)
    field_table = table(80, len(fields), 8)
    method_table = table(88, len(methods), 8)
    class_table = table(96, len(classes), 32)
    for i, string in enumerate(strings):
        u32(string_table + i * 4, len(data))
        data.extend(uleb(len(string)) + string.encode() + b'\0')
    for i, name in enumerate(types):
        u32(type_table + i * 4, si[name])
    for i, (result, params) in enumerate(protos):
        params_offset = 0
        if params:
            align()
            params_offset = len(data)
            data.extend(struct.pack('<I', len(params)))
            data.extend(struct.pack('<' + 'H' * len(params), *(ti[p] for p in params)))
        struct.pack_into('<III', data, proto_table + i * 12, si[shorty(result, params)], ti[result], params_offset)
    for i, (owner, name, result) in enumerate(fields):
        struct.pack_into('<HHI', data, field_table + i * 8, ti[owner], ti[result], si[name])
    for i, (owner, name, result, params) in enumerate(methods):
        struct.pack_into('<HHI', data, method_table + i * 8, ti[owner], protos.index((result, params)), si[name])

    def invoke(index, opcode=0x71):
        return [opcode, index, 0]

    def constant(value, jumbo=False):
        return [0x1b, si[value], 0] if jumbo else [0x1a, si[value]]

    bodies = make_bodies(invoke, constant, ti)
    code_offsets = {}
    for index, units in bodies.items():
        align()
        code_offsets[index] = len(data)
        units = units + [0x0e]
        data.extend(struct.pack('<HHHHII', 8, (code_inputs or {}).get(index, 0), 0, 0, 0, len(units)))
        data.extend(struct.pack('<' + 'H' * len(units), *units))
    for i, owner in enumerate(classes):
        defined = [j for j, method in enumerate(methods) if method[0] == owner]
        offset = len(data)
        static, instance = (field_groups or {}).get(owner, ([], []))
        virtual = [j for j in defined if j in (virtual_methods or set())]
        direct = [j for j in defined if j not in virtual]
        data.extend(uleb(len(static)) + uleb(len(instance)) + uleb(len(direct)) + uleb(len(virtual)))
        for group, access in ((static, 9), (instance, 1)):
            previous = 0
            for j in group:
                data.extend(uleb(j - previous) + uleb(access))
                previous = j
        for group in (direct, virtual):
            previous = 0
            for j in group:
                data.extend(uleb(j - previous) + uleb((method_access or {}).get(j, 1)) + uleb(code_offsets.get(j, 0)))
                previous = j
        struct.pack_into('<IIIIIIII', data, class_table + i * 32,
                         ti[owner], 1, ti[(parents or {}).get(owner, obj)], 0, 0xffffffff, 0, offset, 0)
    u32(32, len(data))
    u32(36, 112)
    u32(40, 0x12345678)
    return data


def lease_dex_fixture(with_strings=True, strings_only=False):
    lease, ctx, screen, map_type = 'LX/5sf;', 'LX/1D4;', 'Lcom/facebook/aura/HatchScreen;', 'Ljava/util/Map;'
    params = (ctx, screen, map_type)
    literals = ['presence_surface', 'host_lease', 'operation_lease', 'lease_ready',
                'token=fixture', 'a@b.example'] if with_strings else []
    if strings_only:
        # No entry/field/keepalive/presence trigger: lease strings alone must
        # walk every method, including arbitrary signatures and jumbo opcodes.
        literals = ['host_lease', 'operation_lease', 'prefix_host_lease', 'HOST_LEASE']
        methods = [('LX/StringOnly;', 'read', 'V', ())]
        return build_dex(methods, [], literals, lambda invoke, const, ti: {
            0: const('host_lease') + const('operation_lease', True) + const('prefix_host_lease') + const('HOST_LEASE')})
    methods = [(lease, 'A00', 'V', params), (lease, 'A00', ctx, params),
               (lease, 'A00', 'V', (ctx, screen, 'Ljava/util/HashMap;')),
               (lease, 'A01', 'V', params), ('LX/Other;', 'A00', 'V', params),
               ('Ljava/lang/String;', 'valueOf', 'Ljava/lang/Object;', ()),
               ('Lkotlin/Helper;', 'call', 'V', ()),
               ('LX/LeaseCaller;', 'early', 'V', ()), ('LX/LeaseCaller;', 'late', 'V', ()),
               ('LX/LeaseCaller;', 'typeOnly', 'V', ()), ('LX/LeaseCaller;', 'wrongOwner', 'V', ()),
               ('Ltop/niunaijun/Host;', 'call', 'V', ()),
               ('LX/LeaseCaller;', 'otherOverload', 'V', ()),
               ('LX/LeaseCaller;', 'wrongName', 'V', ()),
               ('LX/Strings;', 'arbitrary', 'V', (map_type,)),
               ('LX/Strings;', 'arbitrary', ctx, (map_type,))]

    def bodies(invoke, const, ti):
        constants = sum((const(value, i % 2 != 0) for i, value in enumerate(literals)), [])
        return {0: invoke(5) + invoke(6) + constants, 1: invoke(6), 2: invoke(5),
                3: invoke(5), 4: invoke(5), 7: invoke(0) + invoke(1, 0x77) + invoke(0),
                8: invoke(5) * 65 + invoke(0, 0x77) + constants,
                9: [0x22, ti[lease]], 10: invoke(4), 11: invoke(0) + constants,
                12: invoke(2), 13: invoke(3), 14: constants + constants, 15: constants}
    return build_dex(methods, [], literals, bodies)


def presence_v2_fixture():
    owners = ['Lcom/facebook/aura/gateway/connection/OperationLease;',
              'Lcom/facebook/aura/gateway/surface/VisibleSurface;',
              'Lcom/facebook/aura/OtherSurface;', 'LX/Dynamic;',
              'LX/6fe;', 'LX/6fg;', 'LX/7Uv;', 'LX/6feLookalike;']
    methods = [(owner, name, 'V', ()) for owner in owners for name in ('before', 'read', 'after', 'native')]
    methods += [('Ljava/lang/String;', 'valueOf', 'Ljava/lang/String;', ('I',)),
                ('Lkotlin/Helper;', 'call', 'V', ())]
    literals = ['host_lease', 'operation_lease', 'prefix_host_lease', 'PRIVATE_PAYLOAD']
    def bodies(invoke, const, ti):
        bodies = {}
        for owner_index, owner in enumerate(owners):
            i = owner_index * 4
            bodies[i] = invoke(32) + invoke(33, 0x77)
            bodies[i + 1] = (const('host_lease') + const('operation_lease', True)
                             if owner in ('LX/Dynamic;', 'LX/6fe;') else const('prefix_host_lease'))
            bodies[i + 2] = invoke(32) * 45 + const('PRIVATE_PAYLOAD')
        return bodies
    return build_dex(methods, [], literals, bodies)


def routing_and_presence_fixture():
    owner = 'Lcom/facebook/aura/MainActivity;'
    intent = 'Landroid/content/Intent;'
    engine = 'Lcom/facebook/aura/gateway/connection/ConnectionEngine;'
    lease = 'LX/6fe;'
    methods = [(owner, 'onCreate', 'V', ()), (owner, 'noise', 'V', ()),
               (intent, 'getStringExtra', 'Ljava/lang/String;', ('Ljava/lang/String;',)),
               (lease, 'acquire', 'V', ()), (lease, 'snapshot', 'V', ()),
               (lease, 'release', 'V', ()), (engine, 'decision', 'V', ()),
               ('Lcom/facebook/aura/gateway/PresenceTransport;', 'sendPresence', 'V', ()),
               ('Ljava/lang/String;', 'valueOf', 'V', ())]
    fields = [(lease, 'active', 'Z')]
    literals = ['session_id', 'chat_id', 'conversation_id', 'muse://conversation/PRIVATE_ID?token=SECRET',
                'https://example.test/chat/PRIVATE', 'PRIVATE_MESSAGE', 'operation_lease', 'museapp://']
    def bodies(invoke, const, ti):
        # Const-string v0 then invoke-virtual {v1,v0}; the argument is proven.
        # A different key in an unrelated method has no route evidence.
        return {0: const('session_id') + [0x206e, 2, 0x0001],
                1: const('chat_id') + [0x206e, 2, 0x0021],
                3: [0x5c, 0] + const('operation_lease'),
                4: [0x55, 0], 5: [0x5c, 0],
                6: [0x55, 0, 0x38, 2] + invoke(8) * 45 + invoke(5) + invoke(7)}
    return build_dex(methods, fields, literals, bodies)


def notification_v185_fixture():
    post = 'Lcom/facebook/aura/notifications/MessagePoster;'
    route = 'Lcom/facebook/aura/DeepLinkActivity;'
    intent, string = 'Landroid/content/Intent;', 'Ljava/lang/String;'
    notification = 'Landroid/app/Notification;'
    builder = 'Landroid/app/Notification$Builder;'
    channel = 'Landroid/app/NotificationChannel;'
    lease = 'LX/6fe;'
    methods = [
        (post, 'post', 'V', ()),                                  # 0
        (route, 'onNewIntent', 'V', (intent,)),                     # 1
        ('LX/LeaseCaller;', 'late', 'V', ()),                      # 2
        ('LX/LeaseCaller;', 'wrongOwner', 'V', ()),                # 3
        ('LX/LeaseCaller;', 'typeOnly', 'V', ()),                  # 4
        (builder, 'build', notification, ()),                     # 5
        (builder, 'setCategory', builder, (string,)),              # 6
        ('Landroid/app/NotificationManager;', 'notify', 'V', ('I', notification)), # 7
        (channel, '<init>', 'V', (string, 'Ljava/lang/CharSequence;', 'I')), # 8
        ('Landroid/app/PendingIntent;', 'getActivity', 'Landroid/app/PendingIntent;',
         ('Landroid/content/Context;', 'I', intent, 'I')),          # 9
        (intent, 'putExtra', intent, (string, string)),            # 10
        (intent, 'getData', 'Landroid/net/Uri;', ()),               # 11
        ('Landroid/net/Uri;', 'parse', 'Landroid/net/Uri;', (string,)), # 12
        (lease, 'A00', 'V', ()), (lease, 'A01', 'V', ()),          # 13,14
        (lease, 'A02', 'Z', ()), (lease, 'release', 'V', ()),      # 15,16
        ('LX/6feLookalike;', 'A00', 'V', ()),                      # 17
        ('Lcom/facebook/aura/gateway/surface/SurfaceRegistry;', 'registerSurface', 'V', ()), #18
        ('Ljava/lang/String;', 'valueOf', string, ('I',)),         #19
        (lease, 'A03', 'V', ()),                                 #20
        ('LX/LeaseCaller;', 'releaseOnly', 'V', ()),               #21
        ('Ltop/niunaijun/Host;', 'post', 'V', ()),                 #22
        (post, 'wrongRegister', 'V', ()),                         #23
        (post, 'secretKey', 'V', ()),                             #24
        (post, 'rangeExtra', 'V', ()),                            #25
    ]
    literals = ['msg', 'chat_messages', 'session_id', 'notification_id', 'security_token', 'PRIVATE_MESSAGE',
                'hatch://conversation/PRIVATE_ID?token=SECRET', 'aura://thread/PRIVATE_ID', 'SECRET_VALUE']
    def bodies(invoke, const, ti):
        def c(value, reg):
            data = const(value); data[0] |= reg << 8; return data
        def call(index, regs, opcode=0x6e):
            return [opcode | len(regs) << 12 | (regs[4] << 8 if len(regs) == 5 else 0), index,
                    sum(r << (i * 4) for i, r in enumerate(regs[:4]))]
        return {
            0: c('chat_messages', 1) + c('PRIVATE_MESSAGE', 2) + [0x4312] + call(8, [0,1,2,3], 0x70)
                + c('msg', 1) + call(6, [0,1]) + call(5, [0])
                + c('session_id', 1) + c('SECRET_VALUE', 2) + call(10, [0,1,2])
                + call(9, [0,1,2,3], 0x71) + call(7, [0,1,2]),
            1: c('hatch://conversation/PRIVATE_ID?token=SECRET', 0) + call(12, [0], 0x71)
                + c('aura://thread/PRIVATE_ID', 0) + call(12, [0], 0x71) + call(11, [0]),
            2: invoke(19) * 100 + invoke(13) + invoke(14, 0x77) + invoke(15) + invoke(16) + invoke(18),
            3: invoke(17), 4: [0x22, ti[lease]],
            13: invoke(16), 14: invoke(18), 15: invoke(20), 16: invoke(19),
            21: invoke(16) + invoke(20), 22: call(7, [0,1,2]),
            23: c('session_id', 2) + call(10, [0,1,2]),
            24: c('security_token', 1) + call(10, [0,1,2]),
            25: c('notification_id', 5) + [0x0374, 10, 4], # invoke-virtual/range {v4..v6}
        }
    return build_dex(methods, [], literals, bodies)


def notification_dump_fixture():
    owners = ['LX/6he;', 'LX/6ke;', 'LX/6kf;', 'LX/1Rm;', 'LX/6gR;']
    string, intent, bundle = 'Ljava/lang/String;', 'Landroid/content/Intent;', 'Landroid/os/Bundle;'
    methods = [(owner, 'A00', 'V', (intent, '[Ljava/lang/String;', 'Z')) for owner in owners]
    methods += [
        (owners[0], '<init>', 'V', ()),                           # 5
        (owners[0], 'A00', string, (intent, '[Ljava/lang/String;', 'Z')), # 6 return-only overload/no code
        (owners[0], 'wrongRegister', 'V', ()),                    # 7
        (owners[0], 'overwritten', 'V', ()),                      # 8
        (owners[0], 'secretKey', 'V', ()),                        # 9
        ('LX/6heLookalike;', 'post', 'V', ()),                    # 10
        (intent, 'putExtra', intent, (string, string)),           # 11
        (bundle, 'getString', string, (string,)),                 # 12
        ('Landroid/os/BaseBundle;', 'containsKey', 'Z', (string,)), # 13
        ('Ljava/util/Objects;', 'requireNonNull', 'Ljava/lang/Object;', ('Ljava/lang/Object;',)), # 14
        ('Lkotlin/jvm/internal/Intrinsics;', 'checkNotNull', 'V', ('Ljava/lang/Object;',)), # 15
        (owners[0], 'afterCall', 'V', ()),                        # 16
        (owners[0], 'afterBranch', 'V', ()),                      # 17
    ]
    literals = ['conversation_id', 'notification_id', 'thread_id', 'security_token',
                'PRIVATE_MESSAGE', 'PRIVATE_VALUE', 'hatch://thread/PRIVATE_ID', 'PRIVATE_BODY']

    def bodies(invoke, const, ti):
        def c(value, reg, jumbo=False):
            data = const(value, jumbo); data[0] |= reg << 8; return data
        def call(index, regs, opcode=0x6e):
            return [opcode | len(regs) << 12, index, sum(r << (i * 4) for i, r in enumerate(regs))]
        return {
            0: c('conversation_id', 1) + c('PRIVATE_VALUE', 2) + call(11, [0, 1, 2])
               + c('PRIVATE_MESSAGE', 3) + invoke(14) + invoke(15),
            1: c('notification_id', 5, True) + [0x0374, 11, 4],
            2: c('thread_id', 1) + [0x1207] + call(12, [0, 2]),  # move-object v2,v1
            3: c('conversation_id', 1) + call(13, [0, 1]),
            4: invoke(14) * 300 + c('notification_id', 1) + call(11, [0, 1, 2]),
            5: invoke(14, 0x70) + invoke(15, 0x77),
            7: c('conversation_id', 2) + call(11, [0, 1, 2]),
            8: c('conversation_id', 1) + [0x1112] + call(11, [0, 1, 2]),
            9: c('security_token', 1) + c('PRIVATE_BODY', 2) + call(11, [0, 1, 2]),
            10: c('conversation_id', 1) + call(11, [0, 1, 2]),
            16: c('conversation_id', 1) + invoke(14) + call(11, [0, 1, 2]),
            17: c('conversation_id', 1) + [0x0038, 2] + call(11, [0, 1, 2]),
        }
    return build_dex(methods, [], literals, bodies)


def notification_model_fixture(callers_only=False):
    model, helper = 'LX/6hh;', 'LX/6he;'
    caller = 'LX/ModelCaller;'
    string, intent, bundle = 'Ljava/lang/String;', 'Landroid/content/Intent;', 'Landroid/os/Bundle;'
    methods = [
        (model, '<init>', 'V', ()),                              # 0
        (model, '<init>', 'V', (string, 'Z')),                    # 1
        (model, 'getTarget', string, ()),                        # 2
        (model, 'getTarget', 'Ljava/lang/Object;', ()),           # 3 no-code overload
        (helper, 'A00', 'V', (model,)),                          # 4
        (helper, 'A01', string, (intent,)),                      # 5
        (helper, 'A05', 'V', ()),                               # 6
        (helper, 'A05', string, ()),                            # 7 return-only overload
        (helper, 'A02', 'V', ()),                               # 8 wrong name
        ('LX/6heLookalike;', 'A00', 'V', ()),                    # 9 wrong owner
        ('LX/6hhLookalike;', '<init>', 'V', ()),                 # 10 wrong owner
        (intent, 'putExtra', intent, (string, string)),          # 11
        (bundle, 'getString', string, (string,)),                # 12
        ('Landroid/os/BaseBundle;', 'containsKey', 'Z', (string,)), # 13
        ('Ljava/util/Objects;', 'requireNonNull', 'Ljava/lang/Object;', ('Ljava/lang/Object;',)), # 14
        (caller, 'create', 'V', ()),                             # 15
        (caller, 'late', 'V', ()),                               # 16
        (caller, 'wrongOwner', 'V', ()),                         # 17
        (caller, 'typeOnly', 'V', ()),                           # 18
        (caller, 'wrongOpcode', 'V', ()),                        # 19
        (caller, 'invalidKeys', 'V', ()),                        # 20
        ('Landroidx/ModelBridge;', 'call', 'V', ()),              # 21
        ('Ltop/niunaijun/Host;', 'call', 'V', ()),                # 22
    ]
    fields = [(model, 'A00', string), ('LX/Other;', 'A00', 'Z'), (model, 'A01', helper), (model, 'A02', '[I')]
    keys = ['session_id', 'chat_id', 'targetId', 'thread_id', 'session_token', 'target_secret',
            'PRIVATE_MESSAGE', 'PRIVATE_VALUE', 'hatch://session/PRIVATE_ID', 'session_12345']
    for n in range(270):
        methods.append(('LX/Noise;', 'create' + str(n), 'V', ()))

    def bodies(invoke, const, ti):
        def c(value, reg, jumbo=False):
            data = const(value, jumbo); data[0] |= reg << 8; return data
        def call(index, regs, opcode=0x6e):
            return [opcode | len(regs) << 12, index, sum(r << (i * 4) for i, r in enumerate(regs))]
        result = {
            0: invoke(14, 0x70), 1: [0x5b, 0] + invoke(14), 2: [0x54, 2] + invoke(14),
            # Keys precede construction and follow it; values/URI literals never leave the scanner.
            15: c('session_id', 1) + c('PRIVATE_VALUE', 2) + call(11, [0, 1, 2])
                + [0x22, ti[model]] + invoke(0, 0x70) + invoke(1, 0x76)
                + c('chat_id', 5, True) + [0x0374, 11, 4]
                + c('targetId', 1) + [0x1207] + call(12, [0, 2]),
            # Late target calls remain visible after unrelated invoke-detail saturation.
            16: invoke(14) * 320 + invoke(4) + invoke(5, 0x77) + invoke(6) + invoke(7, 0x77)
                + c('thread_id', 1) + call(13, [0, 1]),
            17: invoke(8) + invoke(9) + invoke(10, 0x70) + c('session_id', 1) + call(12, [0, 1]),
            18: [0x22, ti[model]], 19: invoke(0),
            20: invoke(6) + c('session_id', 2) + call(12, [0, 1])
                + c('chat_id', 1) + [0x1112] + call(12, [0, 1])
                + c('targetId', 1) + [0x0038, 2] + call(12, [0, 1])
                + c('session_id', 1) + invoke(14) + call(12, [0, 1])
                + c('session_token', 1) + call(12, [0, 1])
                + c('target_secret', 1) + call(12, [0, 1])
                + c('PRIVATE_MESSAGE', 1) + call(12, [0, 1])
                + c('hatch://session/PRIVATE_ID', 1) + call(12, [0, 1])
                + c('session_12345', 1) + call(12, [0, 1]),
            21: c('targetId', 1) + call(12, [0, 1]) + invoke(6),
            22: invoke(6) + c('session_id', 1) + call(12, [0, 1]),
        }
        for index in range(23, len(methods)):
            result[index] = invoke(0, 0x70) * 3
        return result
    return build_dex(methods, fields, keys, bodies, {model: ([0], [2, 3])},
                     {caller, 'LX/Noise;', 'Landroidx/ModelBridge;', 'Ltop/niunaijun/Host;'} if callers_only else None)


def notification_caller_fixture(callers_only=False):
    owners = ['LX/7UH;', 'LX/4eB;']
    obj, string = 'Ljava/lang/Object;', 'Ljava/lang/String;'
    continuation = 'Lkotlin/coroutines/Continuation;'
    builder = 'Landroid/app/Notification$Builder;'
    methods = []
    for owner in owners:
        methods += [(owner, '<init>', 'V', ()), (owner, '<init>', 'V', (string, continuation)),
                    (owner, 'invokeSuspend', obj, (obj,)), (owner, 'invokeSuspend', 'V', (obj,)),
                    (owner, 'unrelated', 'V', ())]
    methods += [(builder, 'setContentTitle', builder, ('Ljava/lang/CharSequence;',)), # 10
                ('Landroidx/core/app/NotificationCompat$Builder;', 'build', 'Landroid/app/Notification;', ()), # 11
                ('Landroid/os/Bundle;', 'putString', 'V', (string, string)), # 12
                ('Landroid/content/Intent;', 'getStringExtra', string, (string,)), # 13
                ('Ljava/util/Objects;', 'requireNonNull', obj, (obj,)), # 14
                ('LX/7UHLookalike;', '<init>', 'V', ()), # 15
                ('LX/7UHLookalike;', 'invokeSuspend', obj, (obj,)), # 16
                ('LX/Construct;', 'create', 'V', ()), # 17
                ('LX/Construct;', 'late', 'V', ()), # 18
                ('LX/Construct;', 'wrongOpcode', 'V', ()), # 19
                ('LX/Construct;', 'typeOnly', 'V', ()), # 20
                ('LX/Construct;', 'wrongOwner', 'V', ()), # 21
                ('Landroidx/CoroutineBridge;', 'create', 'V', ()), # 22
                ('Ltop/niunaijun/Host;', 'create', 'V', ())] # 23
    fields = [(owners[0], 'A00', string), ('LX/Other;', 'A00', 'Z'),
              (owners[0], 'A01', 'I'), (owners[1], 'A00', obj), (owners[1], 'A01', continuation)]
    literals = ['session_id', 'conversation_id', 'targetId', 'notification_kind',
                'PRIVATE_MESSAGE', 'PRIVATE_VALUE', 'private message content', 'token=PRIVATE_SECRET',
                'hatch://thread/PRIVATE_ID', '', 'session_12345']
    noise_start = len(methods)
    methods += [('Ljava/Noise;', 'call' + str(i), 'V', ()) for i in range(270)]

    def bodies(invoke, const, ti):
        def c(value, reg=0, jumbo=False):
            units = const(value, jumbo); units[0] |= reg << 8; return units
        def call(index, regs, opcode=0x6e):
            return [opcode | len(regs) << 12, index, sum(r << (i * 4) for i, r in enumerate(regs))]
        categories = sum((c(value, jumbo=i % 2 == 0) for i, value in enumerate(literals)), [])
        code = invoke(14) * 320 + sum((invoke(i) for i in range(noise_start, len(methods))), [])
        code += (c('PRIVATE_MESSAGE', 1) + call(10, [0, 1])) * 300 + invoke(11)
        code += c('session_id', 1) + c('PRIVATE_VALUE', 2) + call(12, [0, 1, 2])
        code += c('conversation_id', 5, True) + [0x0374, 12, 4]
        code += c('targetId', 1) + [0x1207] + call(13, [0, 2])
        # Wrong argument, overwritten register, branch and prior call cannot establish a key.
        invalid = c('session_id', 2) + call(13, [0, 1])
        invalid += c('session_id', 1) + [0x1112] + call(13, [0, 1])
        invalid += c('session_id', 1) + [0x0038, 2] + call(13, [0, 1])
        invalid += c('session_id', 1) + invoke(14) + call(13, [0, 1])
        invalid += c('token=PRIVATE_SECRET', 1) + call(13, [0, 1])
        invalid += c('session_12345', 1) + call(13, [0, 1])
        return {0: invoke(14), 2: code + categories, 3: invalid,
                4: invoke(15, 0x70),
                5: invoke(14), 7: code + categories, 8: invalid, 9: invoke(14),
                16: code, 17: invoke(0, 0x70) * 320 + invoke(1, 0x76) + invoke(5, 0x70),
                18: invoke(14) * 320 + invoke(6, 0x76),
                19: invoke(0) + invoke(5, 0x6e), 20: [0x22, ti[owners[0]]],
                21: invoke(15, 0x70), 22: invoke(6, 0x70), 23: invoke(0, 0x70)}
    return build_dex(methods, fields, literals, bodies, {owners[0]: ([0], [2]), owners[1]: ([], [3, 4])},
                     {'LX/Construct;', 'Landroidx/CoroutineBridge;', 'Ltop/niunaijun/Host;'} if callers_only else None)


def fcm_entry_fixture(parents_only=False):
    service = 'Lcom/google/firebase/messaging/FirebaseMessagingService;'
    remote = 'Lcom/google/firebase/messaging/RemoteMessage;'
    notice = 'Lcom/google/firebase/messaging/RemoteMessage$Notification;'
    string, obj = 'Ljava/lang/String;', 'Ljava/lang/Object;'
    child, parent = 'LX/FcmChild;', 'Landroidx/FcmBase;'
    if parents_only:
        return build_dex([(parent, 'onNewToken', 'V', (string,))], [], [], lambda *args: {},
                         parents={parent: service}, virtual_methods={0})
    builder = 'Landroid/app/Notification$Builder;'
    channel = 'Landroid/app/NotificationChannel;'
    methods = [(child, 'onMessageReceived', 'V', (remote,)), # 0
               (child, 'onNewToken', 'V', (string,)),        # 1
               (child, 'onMessageReceived', 'V', (obj,)),   # 2 wrong parameter
               (child, 'onNewToken', obj, (string,)),       # 3 wrong return
               ('LX/Unrelated;', 'onMessageReceived', 'V', (remote,)), # 4 no ancestry
               ('LX/Static;', 'onNewToken', 'V', (string,)), # 5 static
               ('LX/Private;', 'onNewToken', 'V', (string,)), # 6 private/direct
               ('LX/Direct;', 'onNewToken', 'V', (string,)), # 7 direct, never an override
               (remote, 'getData', 'Ljava/util/Map;', ()),   # 8
               (remote, 'getFrom', string, ()),             # 9
               (notice, 'getTitle', string, ()),            # 10
               ('LX/RemoteMessage;', 'getData', obj, ()),   # 11 lookalike
               (remote, 'getData', obj, (string,)),         # 12 not a getter
               (builder, 'setChannelId', builder, (string,)), # 13
               (channel, '<init>', 'V', (string, 'Ljava/lang/CharSequence;', 'I')), # 14
               (builder, '<init>', 'V', ('Landroid/content/Context;', string)), # 15
               ('LX/Unrelated;', 'scan', 'V', ()),          # 16
               ('Ltop/niunaijun/Host;', 'onMessageReceived', 'V', (remote,)), # 17 excluded
               ('LX/Unrelated;', 'invalidOperands', 'V', ()), # 18
               ('LX/Unresolved;', 'onNewToken', 'V', (string,)), # 19 missing parent
               ('LX/CycleA;', 'onNewToken', 'V', (string,)), # 20 cyclic hierarchy
               ('LX/CycleB;', 'placeholder', 'V', ())]      # 21
    literals = ['hatch_notif', 'hatch_notif_PRIVATE_MESSAGE', 'hatch_notif_unused',
                'prefix_hatch_notif', 'HATCH_NOTIF', 'fcm_alerts', 'fcm_updates',
                'PRIVATE_MESSAGE', 'token=PRIVATE_TOKEN', 'hatch://PRIVATE_URI', 'secret_channel']

    def bodies(invoke, const, ti):
        def c(value, reg=0, jumbo=False):
            units = const(value, jumbo); units[0] |= reg << 8; return units
        def call(index, regs, opcode=0x6e):
            return [opcode | len(regs) << 12, index, sum(r << (i * 4) for i, r in enumerate(regs))]
        return {
            0: invoke(11) * 80 + call(8, [0]) + [0x0174, 9, 0] + call(10, [0])
               + c('hatch_notif') + c('hatch_notif_PRIVATE_MESSAGE', jumbo=True)
               + c('PRIVATE_MESSAGE') + c('token=PRIVATE_TOKEN') + c('hatch://PRIVATE_URI'),
            1: c('token=PRIVATE_TOKEN') + invoke(11),
            2: invoke(12), 3: invoke(11), 4: invoke(11), 5: invoke(11), 6: invoke(11), 7: invoke(11),
            16: c('fcm_alerts', 1) + call(13, [0, 1])
                + c('fcm_updates', 5, True) + [0x0476, 14, 4]
                + c('fcm_alerts', 1) + [0x1207] + call(15, [0, 3, 2], 0x70)
                + c('prefix_hatch_notif') + c('HATCH_NOTIF'),
            17: call(8, [0]) + c('hatch_notif') + c('fcm_alerts', 1) + call(13, [0, 1]),
            18: c('PRIVATE_MESSAGE', 2) + call(13, [0, 1])
                + c('fcm_alerts', 1) + [0x1112] + call(13, [0, 1])
                + c('fcm_alerts', 1) + [0x0038, 2] + call(13, [0, 1])
                + c('fcm_alerts', 1) + invoke(11) + call(13, [0, 1])
                + c('secret_channel', 1) + call(13, [0, 1])
                + c('token=PRIVATE_TOKEN', 1) + call(13, [0, 1]),
        }
    parents = {child: parent, 'LX/Static;': service, 'LX/Private;': service, 'LX/Direct;': service,
               'Ltop/niunaijun/Host;': service, 'LX/Unresolved;': 'LX/Missing;',
               'LX/CycleA;': 'LX/CycleB;', 'LX/CycleB;': 'LX/CycleA;'}
    return build_dex(methods, [], literals, bodies, parents=parents,
                     virtual_methods={0, 1, 2, 3, 4, 5, 17, 19, 20}, method_access={5: 9, 6: 2})


def notification_builder_fixture(callers_only=False):
    owners = ['LX/6gB;', 'LX/1S3;']
    obj, string = 'Ljava/lang/Object;', 'Ljava/lang/String;'
    intent, context = 'Landroid/content/Intent;', 'Landroid/content/Context;'
    builder, pending = 'Landroid/app/Notification$Builder;', 'Landroid/app/PendingIntent;'
    methods = []
    for owner in owners:
        methods += [(owner, '<init>', 'V', ()), (owner, 'A00', 'V', ()),
                    (owner, 'A00', obj, ()), (owner, 'invalidKeys', 'V', ())]
    methods += [(builder, 'setContentTitle', builder, ('Ljava/lang/CharSequence;',)), # 8
                ('Landroidx/core/app/NotificationCompat$Builder;', 'build', 'Landroid/app/Notification;', ()), # 9
                ('Landroid/os/Bundle;', 'putString', 'V', (string, string)), # 10
                (intent, 'getStringExtra', string, (string,)), # 11
                ('Ljava/util/Map;', 'get', obj, (obj,)), # 12
                ('Lorg/json/JSONObject;', 'optString', string, (string,)), # 13
                (pending, 'getActivity', pending, (context, 'I', intent, 'I')), # 14
                (pending, 'getBroadcast', pending, (context, 'I', intent, 'I')), # 15
                ('Ljava/util/Objects;', 'requireNonNull', obj, (obj,)), # 16
                ('LX/BuilderCaller;', 'create', 'V', ()), # 17
                ('LX/BuilderCaller;', 'late', 'V', ()), # 18
                ('LX/BuilderCaller;', 'wrongOpcode', 'V', ()), # 19
                ('LX/BuilderCaller;', 'typeOnly', 'V', ()), # 20
                ('LX/BuilderCaller;', 'wrongOwner', 'V', ()), # 21
                ('LX/6gBLookalike;', 'A00', 'V', ()), # 22
                ('Landroidx/BuilderBridge;', 'call', 'V', ()), # 23
                ('Ltop/niunaijun/Host;', 'call', 'V', ())] # 24
    fields = [(owners[0], 'A00', string), ('LX/Other;', 'A00', 'Z'),
              (owners[0], 'A01', 'I'), (owners[1], 'A00', obj), (owners[1], 'A01', intent)]
    literals = ['hatch_notif_type', 'hatch_notif_session_id', 'session_id', 'targetId',
                'PRIVATE_BODY', 'PRIVATE_VALUE', 'hatch_notif_PRIVATE_LITERAL',
                'hatch_notif_secret', 'hatch_notif_12345', 'hatch_notif private message',
                'hatch://thread/PRIVATE_ID']

    def bodies(invoke, const, ti):
        def c(value, reg=0, jumbo=False):
            units = const(value, jumbo); units[0] |= reg << 8; return units
        def call(index, regs, opcode=0x6e):
            return [opcode | len(regs) << 12, index, sum(r << (i * 4) for i, r in enumerate(regs))]
        code = invoke(16) * 320 + (c('PRIVATE_BODY', 1) + call(8, [0, 1])) * 300 + invoke(9)
        code += c('hatch_notif_type', 1) + c('PRIVATE_VALUE', 2) + call(10, [0, 1, 2])
        code += c('hatch_notif_session_id', 5, True) + [0x0274, 12, 4]
        code += c('session_id', 1) + [0x1207] + call(11, [0, 2])
        code += c('targetId', 1) + call(11, [0, 1])
        code += invoke(14) * 300 + invoke(15, 0x77)
        code += c('hatch_notif_PRIVATE_LITERAL') + c('hatch://thread/PRIVATE_ID')
        invalid = c('hatch_notif_type', 2) + call(11, [0, 1])
        invalid += c('hatch_notif_type', 1) + [0x1112] + call(11, [0, 1])
        invalid += c('hatch_notif_type', 1) + [0x0038, 2] + call(12, [0, 1])
        invalid += c('hatch_notif_type', 1) + invoke(16) + call(13, [0, 1])
        for value in literals[8:]:
            invalid += c(value, 1) + call(11, [0, 1])
        return {0: invoke(16), 1: code, 3: invalid,
                4: invoke(16), 5: code, 7: invalid,
                17: invoke(0, 0x70) * 320 + invoke(1) + invoke(4, 0x76),
                18: invoke(16) * 320 + invoke(5, 0x77),
                19: invoke(0) + invoke(4, 0x6e), 20: [0x22, ti[owners[0]]],
                21: invoke(22), 22: code, 23: invoke(2), 24: invoke(1)}
    return build_dex(methods, fields, literals, bodies, {owners[0]: ([0], [2]), owners[1]: ([], [3, 4])},
                     {'LX/BuilderCaller;', 'Landroidx/BuilderBridge;', 'Ltop/niunaijun/Host;'} if callers_only else None)


def notification_flow_fixture(callers_only=False):
    flow = 'LX/29F;'
    models = ['LX/4sB;', 'LX/73x;', 'LX/6gJ;']
    obj, string = 'Ljava/lang/Object;', 'Ljava/lang/String;'
    continuation = 'Lkotlin/coroutines/Continuation;'
    methods = [(flow, '<init>', 'V', ()),                         # 0
               (flow, '<init>', 'V', (models[0],)),             # 1
               (flow, 'emit', obj, (obj, continuation)),        # 2
               (flow, 'emit', 'V', (models[1],)),               # 3
               (flow, 'emit', obj, (models[1],)),               # 4 no code
               (flow, 'emitOther', 'V', ()),                    # 5 excluded body
               (flow, '<clinit>', 'V', ()),                     # 6 excluded metadata
               ('Ljava/util/Objects;', 'requireNonNull', obj, (obj,)), # 7
               ('LX/6gB;', 'A00', 'V', (models[2],)),            # 8 late guest
               ('Landroid/app/Notification$Builder;', 'build', 'Landroid/app/Notification;', ()), # 9
               ('Lkotlin/Helper;', 'suspendCall', obj, ()),      # 10
               ('LX/FlowCaller;', 'create', 'V', ()),            # 11
               ('LX/FlowCaller;', 'late', 'V', ()),              # 12
               ('Landroidx/FlowBridge;', 'call', 'V', ()),        # 13
               ('LX/FlowCaller;', 'typeOnly', 'V', ()),          # 14
               ('LX/FlowCaller;', 'wrongOpcode', 'V', ()),       # 15
               ('LX/FlowCaller;', 'wrongOwner', 'V', ()),        # 16
               ('LX/29FLookalike;', 'emit', 'V', ()),            # 17
               ('Ltop/niunaijun/Host;', 'call', 'V', ()),         # 18
               ('LX/ExcludedBody;', 'call', 'V', ())]           # 19
    fields, groups = [], {}
    for owner in [flow, *models]:
        first = len(fields)
        fields += [(owner, 'A00', obj), (owner, 'A01', 'I'), (owner, 'A02', '[Ljava/lang/String;')]
        groups[owner] = ([first], [first + 1, first + 2])
    for owner in models:
        methods += [(owner, '<init>', 'V', ()), (owner, '<init>', 'V', (string, 'I')),
                    (owner, 'otherMethod', 'V', ())]
    literals = ['PRIVATE_MESSAGE_BODY', 'token=PRIVATE_TOKEN', 'hatch://thread/PRIVATE_ID',
                'hatch_notif_PRIVATE_VALUE']

    def bodies(invoke, const, ti):
        code = sum((const(value, i % 2 == 0) for i, value in enumerate(literals)), [])
        code += invoke(7) * 320 + invoke(8, 0x77) + invoke(9) + invoke(10)
        result = {0: invoke(19), 1: invoke(19), 2: code, 3: invoke(10),
                  5: invoke(19), 6: invoke(19),
                  11: invoke(0, 0x70) * 320 + invoke(1, 0x76) + invoke(2, 0x72),
                  12: invoke(7) * 320 + invoke(3, 0x78), 13: invoke(4, 0x74),
                  14: [0x22, ti[flow]], 15: invoke(0) + invoke(1, 0x74),
                  16: invoke(17), 17: invoke(19), 18: invoke(2)}
        for index in range(20, len(methods)):
            result[index] = invoke(19)
        return result
    return build_dex(methods, fields, literals, bodies, groups,
                     {'LX/FlowCaller;', 'Landroidx/FlowBridge;', 'Ltop/niunaijun/Host;'} if callers_only else None,
                     virtual_methods={2, 3, 4})


def notification_source_fixture(callers_only=False):
    sources = ['LX/2Ax;', 'LX/2BF;']
    models = ['LX/4sB;', 'LX/73x;', 'LX/6gJ;']
    obj, string = 'Ljava/lang/Object;', 'Ljava/lang/String;'
    methods, fields, groups = [], [], {}
    for owner in sources:
        methods += [(owner, '<init>', 'V', ()), (owner, '<init>', 'V', (string,)),
                    (owner, 'invoke', obj, ()), (owner, 'invoke', 'V', ())]
        first = len(fields)
        fields += [(owner, 'A00', obj), (owner, 'A01', 'I'), (owner, 'A02', '[Ljava/lang/String;')]
        groups[owner] = ([first], [first + 1, first + 2])
    for owner in models:
        methods += [(owner, '<init>', 'V', ()), (owner, '<init>', 'V', (string, 'I')),
                    (owner, 'other', 'V', ())]
    methods += [('LX/SourceCaller;', 'create', 'V', ()),             # 17
                ('Landroidx/SourceBridge;', 'call', 'V', ()),        # 18
                ('LX/SourceCaller;', 'wrongOpcode', 'V', ()),       # 19
                ('LX/SourceCaller;', 'typeOnly', 'V', ()),          # 20
                ('LX/SourceCaller;', 'wrongOwner', 'V', ()),        # 21
                ('LX/2AxLookalike;', '<init>', 'V', ()),            # 22
                ('Ltop/niunaijun/Host;', 'call', 'V', ()),          # 23
                ('Ljava/util/Objects;', 'requireNonNull', obj, (obj,)), # 24
                ('Lkotlin/Helper;', 'late', obj, ())]              # 25
    literals = ['PRIVATE_MESSAGE_BODY', 'token=PRIVATE_TOKEN', 'hatch://thread/PRIVATE_ID']

    def bodies(invoke, const, ti):
        private = sum((const(value, i % 2 == 0) for i, value in enumerate(literals)), [])
        code = private + invoke(24) * 320 + invoke(25, 0x77)
        result = {0: code, 1: invoke(24), 2: code, 4: code, 5: invoke(25), 6: code,
                  17: invoke(0, 0x70) * 320 + invoke(1, 0x76) + invoke(2, 0x72)
                      + invoke(4, 0x76) + invoke(6, 0x74),
                  18: invoke(3) + invoke(7, 0x78),
                  19: invoke(0) + invoke(4, 0x74),
                  20: [0x22, ti[sources[0]]], 21: invoke(22, 0x70),
                  23: invoke(0, 0x70) + invoke(8, 0x70)}
        for index in (8, 11, 14):
            result[17] += invoke(index, 0x70) * 320 + invoke(index + 1, 0x76) + invoke(index + 2)
            result[19] += invoke(index) + invoke(index + 1, 0x74)
        # Payload bytes resemble a constructor invoke but must never become a caller.
        result[20] += [0x0300, 2, 3, 0, 0x70, 8, 0]
        return result
    return build_dex(methods, fields, literals, bodies, groups,
                     {'LX/SourceCaller;', 'Landroidx/SourceBridge;', 'Ltop/niunaijun/Host;'} if callers_only else None,
                     virtual_methods={2, 3, 6, 7})


def push_handler_fixture(callers_only=False, malformed=False,
                         handler="Lcom/facebook/aura/notifications/push/AuraPushHandler;"):
    obj, string = 'Ljava/lang/Object;', 'Ljava/lang/String;'
    methods = [(handler, '<init>', 'V', ()), (handler, '<init>', 'V', (string,)),
               (handler, '<clinit>', 'V', ()), (handler, 'handle', 'V', (string,)),
               (handler, 'handle', obj, (string,)), (handler, 'abstractCall', 'V', ()),
               (handler, 'payloadOnly', 'V', ()), (obj, '<init>', 'V', ()),
               ('Lkotlin/Helper;', 'late', obj, ()),
               ('LX/PushCaller;', 'create', 'V', ()), ('LX/PushCaller;', 'call', 'V', ()),
               ('LX/PushCaller;', 'wrongOpcode', 'V', ()), ('LX/PushCaller;', 'typeOnly', 'V', ()),
               ('LX/PushCaller;', 'wrongOwner', 'V', ()),
               (handler[:-1] + 'Lookalike;', 'handle', 'V', (string,)),
               ('Ltop/niunaijun/Host;', 'call', 'V', ()), ('Landroidx/PushBridge;', 'call', 'V', ())]
    fields = [(handler, 'A00', obj), (handler, 'A01', 'I'), (handler, 'A02', '[' + string)]
    literals = ['token=PRIVATE_TOKEN', '', 'hatch://thread/PRIVATE_ID', 'a@private.example',
                'notification_PRIVATE', 'push_PRIVATE', 'PRIVATE_MESSAGE_BODY',
                'thread_PRIVATE', 'PRIVATE_OTHER']

    def bodies(invoke, const, ti):
        constants = const(literals[0]) * 320 + sum(
            (const(value, i % 2 != 0) for i, value in enumerate(literals)), [])
        # All three payload types contain bytes resembling invokes/constants.
        payloads = [0x0100, 1, 0, 0, 0x70, 0, 0x0200, 1, 0x1a, 0, 0x70, 0,
                    0x0300, 2, 3, 0, 0x70, 0, 0]
        return {0: invoke(7, 0x70), 1: invoke(7, 0x76), 2: invoke(8),
                3: [0x1b] if malformed else constants + invoke(7) * 320 + invoke(8, 0x77),
                4: invoke(3, 0x6e) + invoke(8, 0xfa) + [0] + invoke(8, 0xfb) + [0]
                   + [0xfc, 0, 0, 0xfd, 1, 0],
                6: payloads, 9: invoke(0, 0x70) * 320 + invoke(1, 0x76),
                10: sum((invoke(3, op) for op in (*range(0x6e, 0x73), *range(0x74, 0x79))), [])
                    + invoke(4, 0x78) + invoke(5),
                11: invoke(0) + invoke(1, 0x74), 12: [0x22, ti[handler]] + payloads,
                13: invoke(14), 14: const('PRIVATE_MESSAGE_BODY'), 15: invoke(0, 0x70),
                16: invoke(3, 0x74)}

    return build_dex(methods, fields, literals, bodies, {handler: ([0], [1, 2])},
                     {'LX/PushCaller;', 'Landroidx/PushBridge;', 'Ltop/niunaijun/Host;'} if callers_only else None,
                     virtual_methods={3, 4, 5, 6}, method_access={2: 8, 5: 1025})


def push_chain_fixture(part):
    # Caller and one-hop body occur in earlier DEX files than their target roots.
    origin, bgh, dhp, cor = 'LX/5uF;', 'LX/bGh;', 'LX/dHP;', 'LX/3u8;'
    methods = [(origin, 'A00', 'V', ()), (origin, 'run', 'V', ()),
               (bgh, '<init>', 'V', (dhp,)), (dhp, 'state', 'V', ()),
               (cor, 'A04', 'LX/7Kz;', ('LX/4y3;',)),
               (cor, 'A06', 'V', ('Ljava/util/concurrent/CancellationException;', 'LX/0Xv;')),
               ('LX/Hop;', 'first', 'V', ()), ('LX/SecondHop;', 'last', 'V', ()),
               ('LX/Caller;', 'call', 'V', ()), (origin, 'overload', 'V', ('I',)),
               ('LX/5uFExtra;', 'run', 'V', ())]
    fields = [(bgh, 'context', dhp), (dhp, 'state', 'I'), (cor, 'singleton', cor)]
    def bodies(invoke, const, ti):
        return {0: invoke(1, 0x6e), 1: invoke(2, 0x70) + invoke(4) + invoke(5),
                2: invoke(6) + const('token=PRIVATE_TOKEN'), 3: [], 4: invoke(6), 5: invoke(6),
                6: invoke(7), 7: const('PRIVATE_MESSAGE_BODY'),
                8: invoke(0) + invoke(0, 0x77) + invoke(1, 0x74) + invoke(9) + invoke(10, 0x6e)}
    owners = {'callers': {'LX/Caller;'}, 'hop': {'LX/Hop;', 'LX/SecondHop;'},
              'roots': {origin, bgh, dhp, cor}, 'all': {owner for owner, *_ in methods}}[part]
    return build_dex(methods, fields, ['token=PRIVATE_TOKEN', 'PRIVATE_MESSAGE_BODY'], bodies,
                     {bgh: ([], [0]), dhp: ([], [1]), cor: ([2], [])}, owners,
                     virtual_methods={1, 3}, method_access={0: 9, 4: 9, 5: 9})


def push_reference_fixture(part):
    origin, upstream = 'LX/5uF;', 'LX/7uA;'
    methods = [('LX/RefCaller;', 'schedule', 'V', ()),
               ('LX/RefCaller;', 'falseReads', 'V', ()),
               ('LX/RefCaller;', 'Ak5', 'V', ()),
               ('LX/RefCaller;', 'otherBranch', 'V', ()),
               ('LX/RefCaller;', 'typed', upstream, ('[' + upstream,)),
               ('LX/RefHop;', 'schedule', 'V', ()),
               ('LX/RefSecondHop;', 'stop', 'V', ()),
               (upstream, 'entry', 'V', ()),
               ('LX/7uAExtra;', 'entry', 'V', ()),
               ('LX/RefSubclass;', 'placeholder', 'V', ())]
    fields = [(origin, 'a00', origin), (origin, 'A01', origin),
              ('LX/5uFExtra;', 'A00', origin), ('LY/5uF;', 'A00', origin),
              (upstream, 'state', 'I'), ('LX/RefCaller;', 'handler', upstream)]

    def bodies(invoke, const, ti):
        # Payload words resemble field reads, invokes, and type operations.
        payload = [0x0300, 2, 6, 0, 0x62, 0, 0x71, 7, 0x22, ti[upstream]]
        return {0: invoke(5) + sum(([op, 0] for op in range(0x60, 0x67)), [])
                   + invoke(5, 0x77) + const('token=PRIVATE_TOKEN'),
                1: [0x67, 0, 0x52, 0, 0x62, 1, 0x62, 2, 0x62, 3] + payload + invoke(8),
                2: invoke(7, 0x6e),
                3: invoke(7, 0x74) + [0x22, ti[upstream], 0x60, 4, 0x54, 5,
                    0x1c, ti['[' + upstream]],
                4: [], 5: invoke(6), 6: const('PRIVATE_MESSAGE_BODY'), 7: [], 9: []}
    owners = {'callers': {'LX/RefCaller;', 'LX/RefSubclass;'},
              'hop': {'LX/RefHop;', 'LX/RefSecondHop;', upstream}}[part]
    return build_dex(methods, fields, ['token=PRIVATE_TOKEN', 'PRIVATE_MESSAGE_BODY'], bodies,
                     {'LX/RefCaller;': ([], [5])}, owners, parents={'LX/RefSubclass;': upstream})


def attach_upstream_fixture(part):
    handler = 'Lcom/facebook/aura/notifications/push/AuraPushHandler;'
    model, callback, json = 'LX/73x;', handler, 'Lcom/google/gson/JsonObject;'
    push_model, meta = 'LX/6V0;', 'Lcom/facebook/push/PushInfraMetaData;'
    a06_params = (push_model, 'LX/6Ba;', 'Ljava/lang/String;', 'Z', 'Z')
    ak5_params = (meta, 'Ljava/lang/String;', 'Lorg/json/JSONObject;')
    a02_params = ('LX/6Uw;', handler, push_model, 'LX/6Ba;', 'Ljava/lang/String;', 'LX/2XT;')
    attach = 'Lcom/facebook/aura/attach/HatchNodeClientAttachment;'
    event = 'Lcom/facebook/aura/gateway/connection/ConnectionEvent$LifecycleChanged;'
    f0, f1 = 'Lkotlin/jvm/functions/Function0;', 'Lkotlin/jvm/functions/Function1;'
    obj = 'Ljava/lang/Object;'
    methods = [
        (handler, 'A06', 'V', a06_params),                       # 0
        (model, '<init>', 'V', (obj,)),                        # 1
        ('LX/Parser;', 'parse', model, (json,)),               # 2
        (handler, 'Ak5', 'V', ak5_params),                           # 3
        ('LX/Registry;', 'register', 'V', (obj,)),             # 4 erased callback
        (attach, 'a01', 'V', (f0, f1)),                       # 5
        ('LX/5u0;', '<init>', 'V', (f0,)),                    # 6
        ('LX/5v1;', '<init>', 'V', (f1,)),                    # 7
        (event, '<init>', 'V', ()),                           # 8
        ('LX/Connection;', 'dispatch', 'V', (obj,)),           # 9 erased event
        ('LX/Incoming;', 'push', 'V', (json,)),                # 10
        ('LX/Incoming;', 'callbacks', 'V', ()),                # 11
        ('LX/Surface;', 'surface', 'V', ()),                   # 12
        ('LX/Event;', 'event', 'V', ()),                       # 13
        ('LX/Factories;', 'function', f1, ()),                # 14
        (json, 'get', obj, ()),                              # 15
        ('LX/FirstHop;', 'run', 'V', ()),                      # 16
        ('LX/SecondHop;', 'run', 'V', ()),                     # 17
        ('LX/ThirdHop;', 'never', 'V', ()),                    # 18
        ('LX/Decoy;', 'wrongOwner', 'V', ()),                  # 19
        (handler.removesuffix(';') + 'Extra;', 'a06', 'V', (model,)),  # 20
        (handler, 'A060', 'V', (model,)),                      # 21
        ('LX/Decoy;', 'wrongName', 'V', ()),                   # 22
        ('LX/Decoy;', 'typeOnly', 'V', ()),                    # 23
        ('LX/Factories;', 'callback', callback, ()),          # 24
        ('LX/Decoy;', 'unrelated', 'V', (obj,)),               # 25
        ('LX/FunctionImpl;', '<init>', 'V', ()),               # 26
        ('LX/5uF;', 'run', 'V', ()),                          # 27
        ('LX/bGh;', 'A04', 'V', ()),                          # 28
        ('LX/3u8;', 'A06', 'V', ()),                          # 29
        ('LX/6LX;', 'A6S', 'V', ('Ljava/lang/Runnable;', 'J')), # 30
        ('Landroid/os/Handler;', 'postDelayed', 'Z', ('Ljava/lang/Runnable;', 'J')), # 31
        ('LX/5u0;', 'release', 'V', ()),                      # 32
        ('LX/5v1;', 'detach', 'V', ()),                       # 33
        ('LX/Disposable;', 'dispose', 'V', ()),               # 34
        ('LX/Detacher;', 'call', 'V', ()),                    # 35
        (handler, 'A02', 'V', a02_params),                    # 36
        ('LX/Incoming;', 'upstream', 'V', ()),                # 37
        (push_model, '<init>', 'V', (obj,)),                  # 38
        ('LX/PushParser;', 'parse', push_model, (json,)),      # 39
        ('LX/PushParser;', 'erased', obj, (json,)),            # 40
        ('LX/Registry;', 'unregister', 'V', (obj,)),           # 41
        ('LX/6LY;', 'schedule', 'V', ('Ljava/lang/Runnable;', 'J')), # 42
        (handler, 'Ak5', 'V', ()),                            # 43 wrong prototype
        (handler, 'Ak5', obj, ak5_params),                    # 44 wrong return
        (handler, 'ak5', 'V', ak5_params),                    # 45 wrong case
        ('LX/Unrelated;', 'Ak5', 'V', ak5_params),             # 46 wrong owner
        ('LX/73X;', '<init>', 'V', (obj,)),                   # 47 case collision
        ('LX/Decoy;', 'collisions', 'V', ()),                 # 48
        (handler, 'A02', 'V', ()),                            # 49 wrong upstream
        ('L' + handler[1:].lower(), 'Ak5', 'V', ak5_params),            # 50 wrong owner case
        (handler, 'Ak5', 'V', (meta, 'Lorg/json/JSONObject;', 'Ljava/lang/String;')), # 51 wrong order
        (handler, 'Ak5', 'V', (meta, 'Ljava/lang/String;', json)), # 52 wrong JSON type
        (handler, 'A06', 'V', (model,)),                      # 53 wrong A06
        (handler, 'Ak5', 'V', ('Lother/Pushinframetadata;', 'Ljava/lang/String;', 'Lorg/json/JSONObject;')), # 54 wrong metadata simple name case
        (push_model, 'A00', push_model, (json,)),             # 55 exact model JSON factory
        ('LX/5v1;', 'close', 'V', ()),                       # 56 release path
        ('LX/5v1;', 'work', 'V', ()),                        # 57 ordinary handle method
        ('LX/OnlyRegistration;', 'register', 'V', (handler,)), # 58 no Ak5 invoke in this method
    ]
    fields = [('LX/Fields;', 'cAlLbAcK', callback), ('LX/Fields;', 'fUnCtIoN0', f0),
              ('LX/5u0;', 'A00', f0), ('LX/5v1;', 'a01', obj),
              ('LX/6LX;', 'a00', 'Landroid/os/Handler;')]

    def bodies(invoke, const, ti):
        def call(index, registers=(), op=0x71):
            if op in range(0x74, 0x79):
                return [op | len(registers) << 8, index, registers[0] if registers else 0]
            packed = sum(reg << (i * 4) for i, reg in enumerate(registers[:4]))
            return [op | len(registers) << 12 | (registers[4] << 8 if len(registers) > 4 else 0), index, packed]
        return {
            0: call(16),
            2: call(15, (7,), 0x6e) + [0x10c, 0x22, ti[model]] + call(1, (0, 1), 0x70),
            3: call(0, (0, 1, 2, 3, 4)),
            5: [0x22, ti['LX/5u0;']] + call(6, (0, 6), 0x70)
               + [0x22, ti['LX/5v1;']] + call(7, (0, 7), 0x70)
               + [0x162, 1] + call(6, (0, 1), 0x76)
               + call(14) + [0x10c] + call(7, (0, 1), 0x70)
               + [0x122, ti['LX/FunctionImpl;']] + call(6, (0, 1), 0x70),
            10: const('PRIVATE_MESSAGE_BODY') + call(2, (7,)) + [0x0c] + call(0, (0,)),
            11: [0x22, ti[callback]] + call(4, (0,)) + [0x162, 0] + call(4, (1,), 0x77)
                + call(24) + [0x20c] + call(4, (2,))
                + [0x0212] + call(25, (2,)) + call(3, (0, 1, 2)),  # const/4 must kill the old callback provenance
            12: const('presence_surface', True) + const('PRIVATE_TOKEN') + call(16),
            13: [0x22, ti[event]] + call(8, (0,), 0x70) + call(9, (0,)),
            16: call(17), 17: call(18), 18: const('PRIVATE_THIRD_HOP'),
            19: call(20, (0,)), 22: call(21, (0,)), 23: [0x1c, ti[model]],
            27: call(28) + call(29) + [0x12, 0x116, 0] + call(30, (0, 1, 2)),
            28: call(29), 29: call(32),
            30: [0x62, 4, 0x0538, 6] + call(42, (5, 6, 7)) + [0x10a],
            42: call(31, (0, 5, 6, 7), 0x6e),
            32: [0x62, 2] + call(33) + call(34), 33: [0x62, 3] + call(34) + call(41, (0,)),
            35: call(32) + call(33),
            36: call(0, (0, 1, 2, 3, 4)),
            37: call(55, (0,)) + call(39, (0,)) + call(40, (0,)) + call(36, (0, 1, 2, 3, 4, 5), 0x77),
            39: call(15, (7,), 0x6e) + [0x10c, 0x22, ti[push_model]] + call(38, (0, 1), 0x70),
            40: [0x22, ti[push_model]] + call(38, (0, 7), 0x70),
            48: sum((call(i) for i in range(43, 55) if i != 48), []),
            55: call(15, (7,), 0x6e) + [0x10c, 0x22, ti[push_model]] + call(38, (0, 1), 0x70),
            56: call(34) + call(41, (0,)), 57: call(16), 58: call(4, (7,)),
        }
    selected = {'callers': {attach, 'LX/Incoming;', 'LX/Surface;', 'LX/Event;', 'LX/Decoy;'},
                'definitions': {handler, model, callback, 'LX/Parser;', 'LX/FirstHop;', 'LX/SecondHop;', 'LX/ThirdHop;',
                                push_model, 'LX/PushParser;', 'LX/6LY;', 'LX/5uF;', 'LX/bGh;', 'LX/3u8;', 'LX/6LX;', 'LX/5u0;', 'LX/5v1;', 'LX/Detacher;'},
                'all': {owner for owner, *_ in methods}}[part]
    return build_dex(methods, fields, ['presence_surface', 'PRIVATE_MESSAGE_BODY', 'PRIVATE_TOKEN', 'PRIVATE_THIRD_HOP'],
                     bodies, defined_owners=selected, method_access={i: 9 for i in range(len(methods))},
                     code_inputs={2: 1, 5: 2, 10: 1, 30: 3, 39: 1, 40: 1, 42: 3, 55: 1, 58: 1},
                     field_groups={'LX/5u0;': ([2], []), 'LX/5v1;': ([], [3]), 'LX/6LX;': ([4], [])})


def attach_generic_callback_flood():
    dhp = 'LX/dHp;'
    methods = [(dhp, 'Ak5', 'V', ()), (dhp, 'generic', 'V', (dhp,)),
               ('LX/GenericRegistry;', 'register', 'V', ('Ljava/lang/Object;',)),
               ('LX/Flood;', 'run', 'V', ()),
               ('LX/73X;', 'CheckoutCardHandOff', 'V', ()),
               ('LX/Unrelated;', 'Ak5', 'V', ())]
    # This generic interface previously flooded Aura even without any concrete
    # Aura handler, 73x construction, or Ak5 registration provenance.
    return build_dex(methods, [('LX/Flood;', 'A00', dhp), ('LX/6LX;', 'A01', 'Ljava/lang/Object;')], ['PRIVATE_FLOOD_BODY'],
                     lambda invoke, const, ti: {3: const('PRIVATE_FLOOD_BODY') +
                         ([0x62, 0, 0x1071, 1, 0, 0x1071, 2, 0, 0x62, 1, 0x71, 4, 0, 0x71, 5, 0] * 2781)},
                     method_access={i: 9 for i in range(len(methods))})


def prepare(source, work):
    def section(start, end):
        return start + source.split(start, 1)[1].split(end, 1)[0]

    # Compile the actual parser, formatters, metadata description and helpers,
    # including source-file acquisition but excluding guest invocation paths.
    helpers = section('    private data class XrefCandidate(', '    private fun sourceSizeBucket(')
    helpers += section('    private fun sourceSizeBucket(', '    private fun describePresenceCandidate(')
    helpers += re.search(r'private const val PUSH_ORIGIN_SCAN_MODE =\s*"[^"]+"', source)[0].replace('const ', '')
    fixture = r'''
    companion object { @JvmStatic fun main(args: Array<String>) { PresenceEntryTests().run(args) } }
    fun run(args: Array<String>) {
        for (path in args.take(2)) {
            val dumps = LinkedHashMap<String, GatewayMethodDump>()
            val callers = CallerXrefScan(leaseStringTargets, legacyProbes = true)
            val xrefs = ArrayList<XrefCandidate>()
            val bytes = java.io.File(path).readBytes()
            repeat(2) { // split/raw duplicates keep full canonical identities
                val metadata = DexSourceMetadata()
                val result = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                    LinkedHashSet(), LongArray(3), xrefs, dumps, callers, metadata)
                check(!result.second && metadata.skippedEntries == 0L)
            }
            val invoke = presenceDumpClass + "." + "invoke()Ljava/lang/Object;"
            check(dumps.keys == setOf(invoke, presenceDumpClass + "." + "invoke()V", hostDumpClass + ".A05()V"))
            check(dumps.getValue(invoke).invokes == listOf(
                "Ljava/lang/String;.valueOf()Ljava/lang/Object;", "Lkotlin/Helper;.call()V"))
            check(dumps.getValue(hostDumpClass + ".A05()V").invokes == dumps.getValue(invoke).invokes)
            if (path.endsWith("strings.dex")) {
                check(dumps.getValue(invoke).strings == listOf("presence_surface", "entry_ready"))
                check(xrefs.any { it.className == "X.7Ub" && it.target == "presence_surface" })
            } else {
                check(dumps.values.all { it.strings.isEmpty() })
                check(xrefs.isEmpty())
            }
            check(callers.presenceCallers.keys == setOf(
                "LX/Caller;.create()V", "LX/Caller;.call()V", "LX/Caller;.late()V"))
            check(callers.presenceCallers.getValue("LX/Caller;.create()V").targets ==
                listOf(presenceDumpClass + ".<init>()V"))
            check(callers.presenceCallers.getValue("LX/Caller;.call()V").targets.size == 2)
            check(callers.presenceCallers.getValue("LX/Caller;.late()V").targets ==
                listOf(presenceDumpClass + ".<init>()V", invoke))
            for (field in 0..7) check((invoke in callers.fieldReads.readers[field]) ==
                (path.endsWith("strings.dex") && field in setOf(0, 2, 3, 4, 7)))
            val report = describeGatewayMethods(dumps, false)
            check(report.contains("method_dump presence_entry_v1 targets=2 found=3 deadline_hit=0\n"))
            check(report.contains("dump 7Ub.invoke():Object"))
            check(report.contains("dump 7Ub.invoke():V"))
            check(report.contains("dump HatchGatewayConnection\$GatewayConnectionEngineHost.A05():V"))
            check(report.contains("  invoke String.valueOf():Object\n"))
            check(report.contains("  invoke Helper.call():V\n"))
            check(!report.contains("token=fixture") && !report.contains("a@b.example"))
            val callerReport = describeCallerXrefs(callers, false)
            check(callerReport.contains("caller_xref presence_entry_v1 hits=3 dropped=0"))
            check(callerReport.contains("Caller.late():V"))
            check(callerReport.contains("calls 7Ub.<init>():V"))
            check(callerReport.contains("calls 7Ub.invoke():Object"))
            check(!callerReport.contains("Caller.typeOnly") && !callerReport.contains("Host.call"))

            // Existing 9k/8k UTF-8 caps hold with all selectors, huge signatures,
            // multibyte strings, overloads, sentinels and caller omission tails.
            val noisy = GatewayMethodDump(1,
                List(60) { "LX/" + "Long".repeat(40) + ";.call()V" } + "invoke_truncated",
                List(60) { "界".repeat(26) }, 1)
            for (key in dumps.keys.toList()) dumps[key] = noisy
            for (key in gatewayDumpSignatures.keys) dumps[gatewayDumpClass + "." + key] = noisy
            for (name in engineDumpNames) dumps[engineDumpClass + "." + name + "()V"] = noisy
            dumps[engineA0ATarget] = noisy
            dumps[managerDumpClass + ".A00()V"] = noisy
            dumps[gatewayDumpClass + ".A03()V"] = noisy
            val full = describeGatewayMethods(dumps, true)
            check(full.toByteArray(Charsets.UTF_8).size <= 9000)
            check(full.contains("method_dump lines omitted="))
            repeat(60) {
                val key = "LX/Reader$it;.call()V"
                callers.presenceCallers[key] = PresenceEntryCaller(1, List(20) { invoke }, 1)
                val old = CallerXref(1, listOf("LifecycleChanged"), noisy.invokes.take(20), 1)
                callers.callers[key] = old
                callers.engineCallers[key] = old
                callers.stateCallers[key] = old
            }
            val fullCallers = describeCallerXrefs(callers, true)
            check(fullCallers.toByteArray(Charsets.UTF_8).size <= 8000)
            check(!fullCallers.contains("presence_entry callers_omitted=0 "))
            check(fullCallers.contains("target_lines_omitted="))
            // Even saturated caller storage cannot stop the DEX walk.
            val capped = CallerXrefScan(leaseStringTargets, legacyProbes = true)
            repeat(60) { capped.presenceCallers["LX/Reader$it;.call()V"] = PresenceEntryCaller(1, emptyList(), 0) }
            val metadata = DexSourceMetadata()
            parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), capped, metadata)
            check(capped.presenceCallers.size == 60 && capped.presenceDropped == 3L)
        }
        for (path in args.drop(2).take(3)) {
            val dumps = LinkedHashMap<String, GatewayMethodDump>()
            val scan = CallerXrefScan(leaseStringTargets, legacyProbes = true)
            val candidates = ArrayList<XrefCandidate>()
            val bytes = java.io.File(path).readBytes()
            repeat(2) {
                val metadata = DexSourceMetadata()
                val result = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                    LinkedHashSet(), LongArray(3), candidates, dumps, scan, metadata)
                check(!result.second && metadata.skippedEntries == 0L)
            }
            val stringsOnly = path.endsWith("only.dex")
            if (stringsOnly) {
                check(dumps.isEmpty() && scan.leaseCallers.methods.isEmpty() && candidates.isEmpty())
                for ((target, refs) in scan.leaseStrings) check(refs.methods.size ==
                    (if (target == "presence_surface") 0 else 1))
                check(scan.leaseStrings.getValue("host_lease").methods.keys == setOf("LX/StringOnly;.read()V"))
                continue
            }
            val sig = leaseDumpClass + ".A00(" + leaseContextClass +
                "Lcom/facebook/aura/HatchScreen;Ljava/util/Map;)"
            check(dumps.keys == setOf(sig + "V", sig + leaseContextClass))
            check(dumps.getValue(sig + "V").invokes == listOf(
                "Ljava/lang/String;.valueOf()Ljava/lang/Object;", "Lkotlin/Helper;.call()V"))
            check(scan.leaseCallers.methods.keys == setOf("LX/LeaseCaller;.early()V",
                "LX/LeaseCaller;.late()V", "LX/LeaseCaller;.otherOverload()V"))
            check(scan.leaseCallers.dropped == 0L && scan.presenceCallers.isEmpty())
            val withStrings = path.endsWith("strings.dex")
            for (refs in scan.leaseStrings.values) {
                check(refs.methods.keys == if (withStrings) setOf(sig + "V", "LX/LeaseCaller;.late()V",
                    "LX/Strings;.arbitrary(Ljava/util/Map;)V", "LX/Strings;.arbitrary(Ljava/util/Map;)LX/1D4;")
                    else emptySet<String>())
                check(refs.dropped == 0L)
            }
            check(candidates.all { it.target == "presence_surface" })
            check(dumps.getValue(sig + "V").strings == if (withStrings)
                listOf("presence_surface", "host_lease", "operation_lease", "lease_ready") else emptyList<String>())
            val report = describeGatewayMethods(dumps, false)
            check(report.startsWith("method_dump lease_entry_v1 targets=1 found=2 deadline_hit=0\n"))
            check(report.contains("dump 5sf.A00(1D4,HatchScreen,Map):V"))
            check(report.contains("dump 5sf.A00(1D4,HatchScreen,Map):1D4"))
            check(report.contains("  invoke String.valueOf():Object\n"))
            if (withStrings) for (value in leaseStringTargets) check(report.contains("  const-string " + value + "\n"))
            check(!report.contains("token=fixture") && !report.contains("a@b.example"))
            val refs = describeLeaseXrefs(scan, false)
            check(refs.contains("caller_xref lease_entry_v1 target=5sf.A00 hits=3 dropped=0 deadline_hit=0"))
            check(refs.contains("LeaseCaller.late():V"))
            check(!refs.contains("typeOnly") && !refs.contains("wrongOwner") && !refs.contains("Host.call"))
            // Independent collection/output caps; late hits remain visible as
            // omissions even with a saturated legacy xref list and long UTF-8 names.
            val capped = CallerXrefScan(leaseStringTargets, legacyProbes = true)
            for (refs in listOf(capped.leaseCallers) + capped.leaseStrings.values) repeat(101) {
                refs.record("LX/" + "界".repeat(80) + it + ";.call()V", 1)
            }
            val metadata = DexSourceMetadata()
            parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), MutableList(100) {
                    XrefCandidate("X.Noise$it", "read", emptyList(), "V", 1, "keepalive")
                }, LinkedHashMap(), capped, metadata)
            check(capped.leaseCallers.methods.size == 100 && capped.leaseCallers.dropped == 4L)
            for (refs in capped.leaseStrings.values) check(refs.methods.size == 100 &&
                refs.dropped == (if (withStrings) 5L else 1L))
            val full = describeLeaseXrefs(capped, true)
            check(full.toByteArray(Charsets.UTF_8).size <= 4000)
            check(full.lines().count { it.contains("deadline_hit=1") } == 4)
            check(full.lines().count { it.contains("refs_omitted=") } == 4)
            check(!full.contains("refs_omitted=0"))
            val noisy = GatewayMethodDump(1, List(60) { "LX/" + "界".repeat(80) + ";.call()V" },
                List(60) { "界".repeat(26) }, 1)
            for (key in dumps.keys.toList()) dumps[key] = noisy
            check(describeGatewayMethods(dumps, true).toByteArray(Charsets.UTF_8).size <= 9000)
        }
        val v2 = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        val v2bytes = java.io.File(args.last()).readBytes()
        repeat(2) {
            val metadata = DexSourceMetadata()
            val result = parseDexBytes(v2bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), v2, metadata)
            check(!result.second && metadata.skippedEntries == 0L)
        }
        val probes = v2.presenceProbe
        check(probes.classes.keys == setOf("LX/6fe;", "LX/6fg;", "LX/7Uv;", "LX/Dynamic;",
            "Lcom/facebook/aura/gateway/connection/OperationLease;",
            "Lcom/facebook/aura/gateway/surface/VisibleSurface;"))
        for ((owner, entry) in probes.classes) {
            check(entry.methods.size == 4) // Includes methods preceding a string ref and native signatures.
            check(entry.methods.getValue(owner + ".before()V").invokes == listOf(
                "Ljava/lang/String;.valueOf(I)Ljava/lang/String;", "Lkotlin/Helper;.call()V"))
            check(entry.methods.getValue(owner + ".after()V").invokes.size == 40)
            check(entry.methods.getValue(owner + ".after()V").invokesDropped == 5)
            check(entry.methods.values.all { it.strings.isEmpty() })
        }
        val v2report = describePresenceProbe(probes, false)
        check(v2report.startsWith("method_dump presence_probe_v4 found=24"))
        check(v2report.toByteArray(Charsets.UTF_8).size <= 18000)
        check(v2report.contains("probe_dump 6fe.before():V"))
        check(v2report.contains("probe_invoke 6fe.before():V kind=call -> String.valueOf(I):String"))
        check(!v2report.contains("PRIVATE") && !v2report.contains("prefix_host_lease"))
        val noisyProbe = PresenceProbeScan()
        repeat(30) { recordPresenceProbe(noisyProbe, "LX/Noise$it;", PresenceProbeClass()) }
        check(noisyProbe.classes.size == 12 && noisyProbe.dropped == 18L)
        for (owner in presenceProbeClasses) recordPresenceProbe(noisyProbe, owner, probes.classes[owner] ?: PresenceProbeClass())
        val bounded = describePresenceProbe(noisyProbe, true)
        check(bounded.toByteArray(Charsets.UTF_8).size <= 18000 && bounded.contains("deadline_hit=1"))
        for (owner in presenceProbeClasses) check(bounded.contains("probe_class " + owner))
        val expired = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        check(parseDexBytes(v2bytes, LinkedHashMap(), 0L, LinkedHashSet(), LongArray(3),
            ArrayList(), LinkedHashMap(), expired, DexSourceMetadata()).second)
        check(describePresenceProbe(expired.presenceProbe, true).contains("found=0"))
        val routing = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        val routingBytes = java.io.File(args[args.size - 2]).readBytes()
        val routingMeta = DexSourceMetadata()
        parseDexBytes(routingBytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
            LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), routing, routingMeta)
        check(routingMeta.skippedEntries == 0L)
        val routeReport = routing.sessionLink.report(true)
        check(routeReport.contains("session_link_selected=session_id\n"))
        check(routeReport.contains("session_link_key chat_id getter_hits=0"))
        check(routeReport.contains("session_link_scheme muse\n") && routeReport.contains("session_link_scheme museapp\n"))
        check(routing.sessionLink.key("com.facebook.aura.extra_conversation_id"))
        check(!routeReport.contains("PRIVATE") && !routeReport.contains("SECRET") && !routeReport.contains("://"))
        check(routing.sessionLink.report(false).contains("session_link_selected=none"))
        routing.sessionLink.reader("chat_id", "LX/Second;.onCreate()V")
        check(routing.sessionLink.report(true).contains("session_link_selected=none"))
        val evidence = describePresenceProbe(routing.presenceProbe, false)
        check(evidence.contains("probe_correlate field=LX/6fe;.active:Z writes=2 reads=2"))
        check(evidence.contains("probe_field 6fe.acquire():V pc=0 write LX/6fe;.active:Z"))
        check(evidence.contains("probe_field 6fe.snapshot():V pc=0 read LX/6fe;.active:Z"))
        check(evidence.contains("probe_decision ConnectionEngine.decision():V pc=2 op=56 target=4"))
        check(evidence.contains("kind=release -> 6fe.release():V"))
        check(evidence.contains("kind=transport -> PresenceTransport.sendPresence():V"))
        check(!evidence.contains("PRIVATE") && !evidence.contains("SECRET"))
        check(evidence.toByteArray(Charsets.UTF_8).size <= 18000)
        val budgeted = budgetPresenceSection(routeReport + evidence + "legacy detail\n".repeat(10000))
        check(budgeted.startsWith(routeReport + evidence) && budgeted.toByteArray(Charsets.UTF_8).size <= 58000)
        check(budgeted.contains("presence_sections_omitted="))
        // Do not silently select one key after a saturated pool or a partial scan.
        val fullRoutes = SessionLinkScan()
        repeat(64) { n ->
            val key = "conversation_id".mapIndexed { index, c -> if (n and (1 shl index) != 0) c.uppercaseChar() else c }.joinToString("")
            fullRoutes.literal(key)
        }
        check(fullRoutes.keys.size == 32 && fullRoutes.dropped > 0)
        fullRoutes.reader("conversation_id", "LX/First;.onCreate()V")
        check(fullRoutes.report(true).contains("session_link_selected=none"))

        val notifications = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        val notificationBytes = java.io.File(java.io.File(args[0]).parentFile, "notification-v185.dex").readBytes()
        val notificationMetadata = DexSourceMetadata()
        parseDexBytes(notificationBytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
            LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), notifications, notificationMetadata)
        check(notificationMetadata.skippedEntries == 0L)
        val post = notifications.notificationPost.report(false)
        check(post.contains("notification_post_v1 found=1"))
        for (fragment in listOf("NotificationManager;.notify", "category=message", "channel_key=chat_messages importance=high",
                "PendingIntent;.getActivity", "key=session_id relation=operand", "key=notification_id relation=operand",
                "scheme=hatch relation=literal_xref", "scheme=aura relation=literal_xref")) check(post.contains(fragment)) { fragment + post }
        check(Regex("framework_calls=[1-9]").containsMatchIn(post))
        for (line in post.lines().filter { it.startsWith("notification_extras caller=") })
            check(!line.contains("wrongRegister") && !line.contains("secretKey"))
        for (secret in listOf("PRIVATE", "SECRET", "security_token", "top/niunaijun", "://")) check(!post.contains(secret))
        val leases = describePresenceProbe(notifications.presenceProbe, false)
        for (name in listOf("A00", "A01", "A02")) check(leases.contains("target=LX/6fe;.$name("))
        check(leases.contains("lease_caller caller=LX/LeaseCaller;.late()V"))
        check(leases.contains("lease_caller caller=LX/LeaseCaller;.releaseOnly()V"))
        check(leases.contains("lease_pair caller=LX/LeaseCaller;.late()V entry=LX/6fe;.A00()V release=LX/6fe;.release()V"))
        check(leases.contains("surface_registration caller=LX/LeaseCaller;.late()V"))
        check(!leases.contains("wrongOwner") && !leases.contains("typeOnly") && !leases.contains("6feLookalike"))
        check(leases.toByteArray().size <= 18000 && post.toByteArray().size <= 8400)
        // Collection priority as well as report priority: late links survive saturated generic Uri noise.
        val priority = NotificationPostScan()
        repeat(100) { priority.rows.add("deep_link", "notification_deep_link caller=LX/Noise$it;.read()V") }
        priority.rows.add("deep_link", "notification_deep_link caller=LX/Late;.route()V scheme=hatch relation=literal_xref", 3)
        check(priority.report(true).contains("scheme=hatch relation=literal_xref\n"))
        check(Regex("lines_omitted=[1-9]").containsMatchIn(priority.report(true)))
        val releasePriority = LeaseEntryScan()
        repeat(100) { leaseEntryCall(releasePriority, "LX/Noise$it;.create()V", "LX/6fe;.<init>()V", 0) }
        repeat(30) { leaseEntryCall(releasePriority, "LX/Noise$it;.call()V", "LX/6fe;.A03()V", 0) }
        leaseEntryCall(releasePriority, "LX/Late;.close()V", "LX/6fe;.release()V", 0)
        check(releasePriority.report().contains("caller=LX/Late;.close()V pc=0 target=LX/6fe;.release()V"))
        check(!releasePriority.report().contains("<init>"))
        val lateEntries = PresenceProbeScan()
        val lateClass = PresenceProbeClass()
        repeat(48) { lateClass.methods["LX/6fe;.noise$it()V"] = GatewayMethodDump(1, emptyList(), emptyList(), 0) }
        for (name in listOf("A00", "A01", "A02")) lateClass.methods["LX/6fe;.$name()V"] = GatewayMethodDump(1, emptyList(), emptyList(), 0)
        recordPresenceProbe(lateEntries, "LX/6fe;", lateClass)
        val prioritized = describePresenceProbe(lateEntries, true)
        for (name in listOf("A00", "A01", "A02")) check(prioritized.contains("probe_dump 6fe.$name():V access=1 invokes_dropped=0 evidence_dropped=0\n"))

        val exactNotifications = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        val exactBytes = java.io.File(java.io.File(args[0]).parentFile, "notification-dump.dex").readBytes()
        val exactMetadata = DexSourceMetadata()
        repeat(2) { // DEX/split duplicates must not duplicate full method identities.
            parseDexBytes(exactBytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), exactNotifications, exactMetadata)
        }
        check(exactMetadata.skippedEntries == 0L)
        check(exactNotifications.notificationDump.classes.keys == notificationDumpClasses)
        val dump = describeNotificationDump(exactNotifications.notificationDump, false, true)
        check(dump.contains("notification_dump_v1 found=12 targets=5"))
        check(dump.contains("read_only=1 values=0 content=0 guest_invocation=0"))
        check(dump.contains("scan_complete=1 deadline_hit=0"))
        for (owner in notificationDumpClasses) {
            check(dump.contains("notification_class $owner observed=1"))
            check(dump.contains("notification_signature $owner.A00(Landroid/content/Intent;[Ljava/lang/String;Z)V access=1 code=1"))
            check(dump.lines().any { it.startsWith("notification_extra_key caller=$owner.") })
        }
        check(dump.contains("notification_signature LX/6he;.A00(Landroid/content/Intent;[Ljava/lang/String;Z)Ljava/lang/String; access=1 code=0"))
        check(dump.contains("notification_signature LX/6he;.<init>()V access=1 code=1"))
        for (target in listOf("Ljava/util/Objects;.requireNonNull(Ljava/lang/Object;)Ljava/lang/Object;",
                "Lkotlin/jvm/internal/Intrinsics;.checkNotNull(Ljava/lang/Object;)V")) check(dump.contains("target=$target"))
        for (key in listOf("conversation_id", "notification_id", "thread_id")) check(dump.contains("key=$key relation=operand"))
        check(dump.lines().any { it.startsWith("notification_invoke caller=LX/6gR;.") && it.contains("target=Landroid/content/Intent;.putExtra(") })
        for (line in dump.lines().filter { it.startsWith("notification_extra_key ") })
            for (bad in listOf("wrongRegister", "overwritten", "secretKey", "afterCall", "afterBranch")) check(!line.contains(bad))
        for (secret in listOf("PRIVATE", "security_token", "Lookalike", "://")) check(!dump.contains(secret))
        check(Regex("lines_omitted=[1-9]").containsMatchIn(dump))
        check(dump.toByteArray().size <= 16500)
        val missingNotifications = describeNotificationDump(NotificationDumpScan(), true, false)
        check(missingNotifications.contains("found=0 targets=5") && missingNotifications.contains("scan_complete=0 deadline_hit=1"))
        for (owner in notificationDumpClasses) check(missingNotifications.contains("notification_class $owner observed=0"))
        val exported = budgetPresenceSection(post + leases + dump + "legacy detail\n".repeat(10000))
        check(exported.startsWith(post + leases + dump) && exported.toByteArray().size <= 58000)

        val modelScan = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        val modelFiles = listOf("notif-model-callers.dex", "notif-model.dex")
        for ((index, file) in modelFiles.withIndex()) {
            val modelMeta = DexSourceMetadata()
            val modelBytes = java.io.File(java.io.File(args[0]).parentFile, file).readBytes()
            val result = parseDexBytes(modelBytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), modelScan, modelMeta)
            check(!result.second && modelMeta.skippedEntries == 0L)
            if (index == 0) {
                check(!modelScan.notificationModel.observed)
                check(modelScan.notificationModel.callerMethods == 274L)
            }
        }
        val modelReport = modelScan.notificationModel.report(false, true)
        check(modelReport.contains("notif_model_v1 found="))
        check(modelReport.contains("read_only=1 values=0 content=0 guest_invocation=0"))
        check(modelReport.contains("scan_complete=1 deadline_hit=0"))
        check(modelReport.contains("observed=1 fields=3 methods=4"))
        check(modelReport.contains("notif_model_field LX/6hh;.A00:Ljava/lang/String; access=9 static=1"))
        check(modelReport.contains("notif_model_field LX/6hh;.A01:LX/6he; access=1 static=0"))
        check(modelReport.contains("notif_model_field LX/6hh;.A02:[I access=1 static=0"))
        for (signature in listOf("<init>()V", "<init>(Ljava/lang/String;Z)V", "getTarget()Ljava/lang/String;", "getTarget()Ljava/lang/Object;"))
            check(modelReport.contains("notif_model_signature LX/6hh;.$signature access=1 code="))
        check(modelReport.contains("getTarget()Ljava/lang/Object; access=1 code=0"))
        check(modelReport.contains("notif_model_field_access caller=LX/6hh;"))
        check(modelReport.contains("notif_model_invoke caller=LX/6hh;"))
        for (target in listOf("LX/6hh;.<init>()V", "LX/6hh;.<init>(Ljava/lang/String;Z)V",
                "LX/6he;.A00(LX/6hh;)V", "LX/6he;.A01(Landroid/content/Intent;)Ljava/lang/String;",
                "LX/6he;.A05()V", "LX/6he;.A05()Ljava/lang/String;")) check(modelReport.contains("target=$target"))
        for (key in listOf("session_id", "chat_id", "targetId", "thread_id")) check(modelReport.contains("key=$key relation=operand"))
        check(modelReport.contains("notif_model_caller caller=Landroidx/ModelBridge;.call()V"))
        check(modelReport.lines().any { it.startsWith("notif_model_extra_key caller=Landroidx/ModelBridge;.call()V") })
        for (bad in listOf("wrongOwner", "typeOnly", "wrongOpcode", "Lookalike", "Ltop/niunaijun/", "PRIVATE", "token", "secret", "://", "12345"))
            check(!modelReport.contains(bad)) { bad }
        check(modelReport.lines().none { it.startsWith("notif_model_extra_key ") && it.contains("invalidKeys") })
        check(Regex("probe_lane construct retained=256 lines_omitted=[1-9]").containsMatchIn(modelReport))
        check(modelReport.toByteArray().size <= 11500)
        val modelMissing = expired.notificationModel.report(true, false)
        check(modelMissing.contains("found=0") && modelMissing.contains("scan_complete=0 deadline_hit=1"))
        val modelExport = budgetPresenceSection(modelReport + post + leases + dump + "legacy detail\n".repeat(10000))
        check(modelExport.startsWith(modelReport + post + leases + dump) && modelExport.toByteArray().size <= 58000)
        // Saturation of unrelated targets never hides the other caller/key lanes.
        check(modelReport.contains("probe_lane A00 retained=1"))
        check(modelReport.contains("probe_lane A01 retained=1"))
        check(modelReport.contains("probe_lane A05 retained=4"))
        val beforeSites = modelScan.notificationModel.callSites
        parseDexBytes(notificationBytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
            LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), modelScan, DexSourceMetadata())
        check(modelScan.notificationModel.callSites == beforeSites) // IDs never leak between DEX files.

        val coroutineScan = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        for ((index, file) in listOf("notif-callers-only.dex", "notif-callers.dex").withIndex()) {
            val meta = DexSourceMetadata()
            val bytes = java.io.File(java.io.File(args[0]).parentFile, file).readBytes()
            val result = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), coroutineScan, meta)
            check(!result.second && meta.skippedEntries == 0L)
            if (index == 0) check(coroutineScan.notificationCaller.classes.values.all { !it.observed && it.callSites > 0 })
        }
        val coroutineReport = coroutineScan.notificationCaller.report(false, true)
        check(coroutineReport.contains("method_dump notif_caller_v1 found="))
        check(coroutineReport.contains("read_only=1 values=0 content=0 guest_invocation=0"))
        check(coroutineReport.contains("scan_complete=1 deadline_hit=0"))
        for (owner in notificationCallerClasses) {
            check(coroutineReport.contains("notif_caller_control owner=$owner observed=1 fields=2 methods=4"))
            check(coroutineReport.contains("notif_caller_field $owner.A00:"))
            check(coroutineReport.contains("notif_caller_field $owner.A01:"))
            for (signature in listOf("<init>()V", "<init>(Ljava/lang/String;Lkotlin/coroutines/Continuation;)V",
                    "invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object;", "invokeSuspend(Ljava/lang/Object;)V"))
                check(coroutineReport.contains("notif_caller_signature $owner.$signature access=1 code="))
            check(coroutineReport.contains("notif_caller_builder caller=$owner.invokeSuspend("))
            for (method in listOf("setContentTitle", "build"))
                check(coroutineReport.lines().any { it.startsWith("notif_caller_builder caller=$owner.") && it.contains(";.$method(") })
            check(coroutineReport.contains("notif_caller_invoke caller=$owner.<init>()V"))
            check(coroutineReport.contains("notif_caller_invoke caller=$owner.invokeSuspend("))
            check(coroutineReport.contains("target=$owner.<init>()V"))
        }
        for (key in listOf("session_id", "conversation_id", "targetId")) check(coroutineReport.contains("key=$key relation=operand"))
        check(coroutineReport.lines().none { it.startsWith("notif_caller_extra_key ") && it.contains("invokeSuspend(Ljava/lang/Object;)V ") })
        for (category in listOf("session", "chat", "target", "notification", "text", "sensitive", "uri", "empty", "identifier"))
            check(coroutineReport.contains("category=$category")) { category }
        check(coroutineReport.contains("caller=Landroidx/CoroutineBridge;.create()V"))
        check(coroutineReport.contains("caller=LX/Construct;.late()V"))
        for (bad in listOf("PRIVATE", "private message", "token=", "://", "session_12345", "Lookalike",
                "wrongOpcode", "wrongOwner", "typeOnly", "unrelated", "Ltop/niunaijun/")) check(!coroutineReport.contains(bad)) { bad }
        check(coroutineReport.toByteArray().size <= 14000)
        check(Regex("probe_lane invoke retained=256 lines_omitted=[1-9]").containsMatchIn(coroutineReport))
        val coroutineEmpty = expired.notificationCaller.report(true, false)
        check(coroutineEmpty.contains("found=0") && coroutineEmpty.contains("scan_complete=0 deadline_hit=1"))
        for (owner in notificationCallerClasses) check(coroutineEmpty.contains("owner=$owner observed=0"))
        val exportedCallers = budgetPresenceSection(coroutineReport + modelReport + post + leases + "legacy detail\n".repeat(10000))
        check(exportedCallers.startsWith(coroutineReport + modelReport + post + leases))
        check(exportedCallers.toByteArray().size <= 58000)
        val coroutineSites = coroutineScan.notificationCaller.classes.values.sumOf { it.callSites }
        parseDexBytes(notificationBytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
            LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), coroutineScan, DexSourceMetadata())
        check(coroutineScan.notificationCaller.classes.values.sumOf { it.callSites } == coroutineSites)

        // Loading metadata must not initialize a guest. This fixture's static
        // initializer and methods throw if any probe accidentally invokes them.
        val fcmScan = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        val fcmXrefs = ArrayList<XrefCandidate>()
        for ((index, file) in listOf("fcm-entry.dex", "fcm-parent.dex").withIndex()) {
            val bytes = java.io.File(java.io.File(args[0]).parentFile, file).readBytes()
            val meta = DexSourceMetadata()
            val parsed = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), fcmXrefs, LinkedHashMap(), fcmScan, meta)
            check(!parsed.second && meta.skippedEntries == 0L)
            if (index == 0) check(!fcmScan.fcmEntry.report(false, false).contains("fcm_override caller=LX/FcmChild;"))
        }
        val fcmReport = fcmScan.fcmEntry.report(false, true)
        check(fcmReport.startsWith("method_dump fcm_entry_v1 found="))
        check(fcmReport.contains("read_only=1 values=0 content=0 tokens=0 guest_invocation=0"))
        check(fcmReport.contains("subclasses=5 overrides=3 getters=3 hatch_notif_xrefs=2 channel_calls=9"))
        check(fcmReport.contains("hierarchy_unresolved=2"))
        check(fcmReport.contains("scan_complete=0 deadline_hit=0"))
        check(fcmReport.contains("fcm_subclass owner=LX/FcmChild; super=Landroidx/FcmBase;"))
        check(fcmReport.contains("fcm_subclass owner=Landroidx/FcmBase; super=" + FcmEntryScan.service))
        check(fcmReport.contains("fcm_override caller=LX/FcmChild;.onMessageReceived(" + FcmEntryScan.remote + ")V access=1 code=1"))
        check(fcmReport.contains("fcm_override caller=LX/FcmChild;.onNewToken(Ljava/lang/String;)V access=1 code=1"))
        check(fcmReport.contains("fcm_override caller=Landroidx/FcmBase;.onNewToken(Ljava/lang/String;)V access=1 code=0"))
        for (owner in listOf("Unrelated", "Static", "Private", "Direct", "Unresolved", "CycleA"))
            check(!fcmReport.contains("fcm_override caller=LX/$owner;"))
        for (method in listOf("getData()Ljava/util/Map;", "getFrom()Ljava/lang/String;", "getTitle()Ljava/lang/String;")) {
            check(fcmReport.lines().any { it.startsWith("fcm_getter ") && it.contains(method) })
            check(fcmReport.lines().any { it.startsWith("fcm_entry_invoke ") && it.contains(method) })
        }
        check(fcmReport.lines().any { it.startsWith("fcm_getter ") && it.contains("opcode=116") })
        check(fcmReport.lines().count { it.startsWith("fcm_hatch_notif ") } == 2)
        check(fcmReport.contains("key=hatch_notif match=exact") && fcmReport.contains("key=hatch_notif match=prefix"))
        for (id in listOf("fcm_alerts", "fcm_updates")) check(fcmReport.contains("channel_id=$id relation=operand"))
        check(fcmReport.lines().filter { it.startsWith("fcm_channel ") && it.contains(".invalidOperands(") }.all { it.contains("channel_id=unknown") })
        for (privateValue in listOf("PRIVATE_MESSAGE", "PRIVATE_TOKEN", "PRIVATE_URI", "secret_channel", "hatch_notif_unused", "prefix_hatch_notif", "HATCH_NOTIF", "Ltop/niunaijun/Host;"))
            check(!fcmReport.contains(privateValue))
        check(fcmXrefs.isEmpty()) // FCM evidence must never feed guest invocation candidates.
        check(fcmReport.toByteArray(Charsets.UTF_8).size <= 9000)
        val emptyFcm = expired.fcmEntry.report(true, false)
        check(emptyFcm.startsWith("method_dump fcm_entry_v1 found=0"))
        check(emptyFcm.contains("scan_complete=0 deadline_hit=1"))
        check(emptyFcm.contains("zero_hits=not_proof_of_absence"))
        val crowded = FcmEntryScan()
        repeat(300) { index ->
            val owner = "LX/Service$index;"
            crowded.parent(owner, FcmEntryScan.service)
            crowded.entry(owner, "onNewToken(Ljava/lang/String;)V", 1, false, true)
            crowded.hatch(owner + ".read()V", index, true)
        }
        check(crowded.entriesDropped == 44L)
        val crowdedReport = crowded.report(false, true)
        check(crowdedReport.contains("entries_dropped=44") && crowdedReport.contains("scan_complete=0"))
        check(crowdedReport.toByteArray(Charsets.UTF_8).size <= 9000)
        check(crowdedReport.contains("lines_omitted=") && !crowdedReport.contains("lines_omitted=0\nfcm_hatch_notif"))
        check(budgetPresenceSection(fcmReport + "tail\n".repeat(20000)).startsWith(fcmReport))
        check(budgetPresenceSection(fcmReport + "tail\n".repeat(20000)).toByteArray(Charsets.UTF_8).size <= 58000)
        println("PASS historical fixture: actual Kotlin FCM cross-DEX inheritance, exact overrides, late getters, xrefs, channel operands, privacy, cycles and caps")

        val builderScan = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        val builderXrefs = ArrayList<XrefCandidate>()
        for ((index, file) in listOf("notif-builder-callers.dex", "notif-builder.dex").withIndex()) {
            val bytes = java.io.File(java.io.File(args[0]).parentFile, file).readBytes()
            val meta = DexSourceMetadata()
            val parsed = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), builderXrefs, LinkedHashMap(), builderScan, meta)
            check(!parsed.second && meta.skippedEntries == 0L)
            if (index == 0) {
                val partial = builderScan.notificationBuilder.report(false, false)
                check(partial.contains("owner=LX/6gB; observed=0"))
                check(partial.contains("notif_builder_caller caller=LX/BuilderCaller;"))
            }
        }
        check(builderXrefs.isEmpty())
        val builderReport = builderScan.notificationBuilder.report(false, true)
        check(builderReport.startsWith("method_dump notif_builder_v1 found="))
        check(builderReport.contains("read_only=1 values=0 content=0 guest_invocation=0"))
        for (owner in notificationBuilderClasses) {
            check(builderReport.contains("notif_builder_control owner=$owner observed=1 fields=2 methods=4"))
            for (field in listOf("A00", "A01")) check(builderReport.contains("notif_builder_field $owner.$field:"))
            for (method in listOf("<init>()V", "A00()V", "A00()Ljava/lang/Object;", "invalidKeys()V"))
                check(builderReport.contains("notif_builder_signature $owner.$method access=1 code="))
            check(builderReport.contains("A00()Ljava/lang/Object; access=1 code=0"))
            for (key in listOf("hatch_notif_type", "hatch_notif_session_id"))
                check(builderReport.lines().any { it.startsWith("notif_builder_hatch_notif caller=$owner.A00()V ") && it.contains("key=$key relation=operand") })
            for (key in listOf("session_id", "targetId"))
                check(builderReport.lines().any { it.startsWith("notif_builder_extra_key caller=$owner.A00()V ") && it.contains("key=$key relation=operand") })
            for (method in listOf("setContentTitle", "build"))
                check(builderReport.lines().any { it.startsWith("notif_builder_builder caller=$owner.") && it.contains(";.$method(") })
            for (method in listOf("getActivity", "getBroadcast"))
                check(builderReport.lines().any { it.startsWith("notif_builder_pending_intent caller=$owner.") && it.contains("Landroid/app/PendingIntent;.$method(") })
            check(builderReport.contains("notif_builder_invoke caller=$owner.<init>()V"))
        }
        for (caller in listOf("LX/BuilderCaller;.create()V", "LX/BuilderCaller;.late()V", "Landroidx/BuilderBridge;.call()V"))
            check(builderReport.contains("notif_builder_caller caller=$caller"))
        check(builderReport.lines().none { it.contains("invalidKeys()V ") && it.contains("key=") })
        for (bad in listOf("PRIVATE_", "hatch_notif_secret", "hatch_notif_12345", "private message", "hatch://",
                "wrongOpcode", "typeOnly", "wrongOwner", "Lookalike", "Ltop/niunaijun/")) check(!builderReport.contains(bad)) { bad }
        check(builderReport.toByteArray().size <= 14000)
        check(Regex("probe_lane pending_intent retained=256 lines_omitted=[1-9]").containsMatchIn(builderReport))
        val emptyBuilder = expired.notificationBuilder.report(true, false)
        check(emptyBuilder.contains("found=0") && emptyBuilder.contains("scan_complete=0 deadline_hit=1"))
        for (owner in notificationBuilderClasses) check(emptyBuilder.contains("owner=$owner observed=0"))
        val protectedBuilders = builderReport + fcmReport + leases
        val exportBuilders = budgetPresenceSection(protectedBuilders + "tail\n".repeat(20000))
        check(exportBuilders.startsWith(protectedBuilders) && exportBuilders.toByteArray().size <= 58000)
        println("PASS historical fixture: actual Kotlin exact builder fields/methods, full operand keys, late builder/PendingIntent targets, reverse callers, privacy and caps")

        val defaultScan = CallerXrefScan(leaseStringTargets)
        for (file in listOf("presence-v2.dex", "notification-v185.dex", "notification-dump.dex",
                "notif-model.dex", "notif-callers.dex", "fcm-entry.dex", "notif-builder.dex", "notif-flow.dex", "notif-source.dex")) {
            val bytes = java.io.File(java.io.File(args[0]).parentFile, file).readBytes()
            val meta = DexSourceMetadata()
            val result = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), defaultScan, meta)
            check(!result.second && meta.skippedEntries == 0L)
        }
        for (lane in listOf("notificationBuilder", "fcmEntry", "presenceProbe", "notificationCaller",
                "notificationModel", "notificationPost", "notificationDump", "pushUpstream", "pushHandler",
                "notificationSource", "notificationFlow", "sessionLink")) {
            val field = defaultScan.javaClass.getDeclaredField(lane + "\$delegate")
            field.isAccessible = true
            check(!(field.get(defaultScan) as Lazy<*>).isInitialized()) { lane }
        }
        // Exercise production assembly, including acquisition and the shared deadline.
        // Origin is last: legacy methods in earlier DEX files must not spend its budget.
        val scanSources = listOf("push-upstream-callers.dex", "push-upstream.dex", "push-handler-callers.dex", "push-handler-malformed.dex", "notif-source-callers.dex", "notif-source.dex", "notif-flow-callers.dex", "notif-builder.dex", "fcm-entry.dex", "presence-v2.dex",
            "notif-callers.dex", "notif-model.dex", "notification-v185.dex", "notification-dump.dex", "notif-flow.dex", "push-origin-callers.dex", "push-origin.dex")
            .map { DexScanSource(File(File(args[0]).parentFile, it).path, DexSourceKind.sourceDir) }
        val (methodReport, productionReport, productionCandidates) = scanDexMethods(scanSources, ArrayList(), LinkedHashMap())
        check(productionReport.startsWith("attach_push_coverage_v1920 classes_scanned="))
        check(productionReport.indexOf("attach_push_73x_v1920") < productionReport.indexOf("method_dump push_origin_v1"))
        check(productionReport.contains("push_origin_caller caller=Landroidx/PushBridge;"))
        check(productionReport.contains("scan_complete=1 deadline_hit=0"))
        check(methodReport.startsWith(PUSH_ORIGIN_SCAN_MODE))
        val productionInventory = inventoryTargetDex(scanSources)
        check(productionInventory.sources.size < scanSources.size && productionInventory.complete)
        val sourceCount = productionInventory.sources.size
        check(methodReport.contains("sources=$sourceCount/$sourceCount dex_parsed=$sourceCount"))
        check(methodReport.contains("scope=target_dex") && methodReport.contains("target_dex_inventory_v1920"))
        check(productionCandidates.isEmpty())
        for (retired in listOf("notif_builder_v1", "fcm_entry_v1", "presence_probe_v4", "notif_caller_v1",
                "notif_model_v1", "notification_post_v1", "notification_dump_v1", "push_upstream_v1",
                "push_handler_v1", "notif_source_v1", "notif_flow_v1", "gateway_entry_v1",
                "lifecycle_dispatch_v1", "presence_entry_v1", "lease_entry_v1", "session_link_v1",
                "field_reads_", "caller_xref", "string_scan", "xref_scan", "package_scan")) {
            check(!(productionReport + methodReport).contains(retired)) { retired }
        }
        for (secret in listOf("PRIVATE", "SECRET", "token=", "hatch://"))
            check(!productionReport.contains(secret)) { secret }
        check((productionReport + methodReport).toByteArray(Charsets.UTF_8).size <= NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES)
        println("PASS 1.9.6 production scan leaves all legacy collectors uninitialized, reaches late origin DEX and keeps priority Aura lanes first and origin within the full budget")

        val chainSources = listOf("chain-all.dex")
            .map { DexScanSource(File(File(args[0]).parentFile, it).path, DexSourceKind.sourceDir) }
        val (chainMetadata, chainReport, _) = scanDexMethods(chainSources, ArrayList(), LinkedHashMap())
        check(chainReport.contains("method_dump push_chain_v1920 found=3"))
        check(chainReport.contains("sources_completed=1/1"))
        check(chainReport.contains("class_percent=100"))
        for ((request, actual) in listOf("LX/BGH;" to "LX/bGh;", "LX/DHP;" to "LX/dHP;", "LX/3U8;" to "LX/3u8;")) {
            check(chainReport.contains("requested_descriptor=$request resolved_descriptor=$actual defined=1"))
            check(chainReport.contains("push_chain_field $actual."))
            check(chainReport.contains("push_chain_signature $actual."))
        }
        check(chainReport.contains("push_chain_signature LX/bGh;.<init>(LX/dHP;)V"))
        check(chainReport.contains("push_chain_signature LX/3u8;.A04(LX/4y3;)LX/7Kz;"))
        check(chainReport.contains("push_chain_invoke depth=1 caller=LX/Hop;.first()V pc=0 opcode=113 target=LX/SecondHop;.last()V"))
        check(!chainReport.contains("push_chain_invoke depth=1 caller=LX/SecondHop;"))
        val entryRows = chainReport.lines().filter { it.startsWith("push_origin_entry_caller ") }
        check(entryRows.count { "caller=LX/Caller;" in it } == 3) { entryRows }
        check(entryRows.none { "overload" in it || "5uFExtra" in it })
        check(entryRows.any { "opcode=119" in it } && entryRows.any { "opcode=116" in it })
        check(!chainReport.contains("PRIVATE") && !chainReport.contains("token="))
        check((chainReport + chainMetadata).toByteArray(Charsets.UTF_8).size <= NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES)
        val cappedChain = PushChainScan()
        repeat(2500) { cappedChain.callers.add("push_origin_entry_caller caller=LX/C$it;.call()V target=LX/5uF;.run()V") }
        val cappedReport = cappedChain.report(true, false, 0, 20000)
        check(cappedReport.contains("scope=static_noarg_void_and_run scan_complete=0 reason=output_budget"))
        check(cappedReport.toByteArray(Charsets.UTF_8).size <= 20000)
        val timedChain = CallerXrefScan(leaseStringTargets)
        val timed = parseDexBytes(File(chainSources.last().path).readBytes(), LinkedHashMap(), 0L,
            LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), timedChain, DexSourceMetadata())
        check(timed.second)
        val timedReport = timedChain.pushChain.report(false, true, 0, 20000)
        check(timedReport.contains("scan_complete=0 deadline_hit=1 reason=deadline"))
        check(timedReport.contains("class_percent=0 denominator=known_dex"))
        val missingSource = scanDexMethods(chainSources + DexScanSource("missing-fixture.dex", DexSourceKind.split), ArrayList(), LinkedHashMap())
        check(missingSource.second.contains("reason=source_or_parse_error"))
        check(missingSource.second.lineSequence().single { it.startsWith("push_chain_coverage ") }.contains("source_inventory_complete=0"))
        println("PASS 1.9.12 three class case resolution, exact prototypes, cross-DEX one hop, all explicit entry caller sites, deadline/output/error completeness and privacy")

        for (owner in listOf("LX/5uF;", "Lx/5Uf;", "X.5UF", "Lx.5uF;"))
            for (name in listOf("A00", "a00")) check(PushReferenceScan.singletonField(owner, name))
        for (owner in listOf("[LX/5uF;", "LX/5uFExtra;", "LY/5uF;"))
            check(!PushReferenceScan.singletonField(owner, "A00"))
        check(!PushReferenceScan.singletonField("LX/5uF;", "A001"))
        val referenceSources = listOf("reference-hop.dex", "reference-callers.dex")
            .map { DexScanSource(File(File(args[0]).parentFile, it).path, DexSourceKind.split) }
        val references = scanPushReferences(referenceSources)
        check(references.contains("classes_scanned=5/5 class_percent=100")) { references }
        check(references.contains("source_inventory_complete=1 sources_completed=2/2"))
        check(references.contains("push_refs_singleton_v1920 scan_complete=1 deadline_hit=0 reason=none reference_sites=7"))
        check(references.contains("push_refs_upstream_v1920 scan_complete=1"))
        check(references.contains("resolved_field=LX/5uF;.a00:LX/5uF; case_sensitive=0"))
        val referenceRows = references.lines().filter { it.startsWith("push_refs_singleton_reference ") }
        check(referenceRows.size == 7 && referenceRows.all { "caller=LX/RefCaller;.schedule()V" in it })
        check(references.contains("depth=0 caller=LX/RefCaller;.schedule()V pc=0 opcode=113 target=LX/RefHop;.schedule()V"))
        check(references.contains("depth=1 caller=LX/RefHop;.schedule()V pc=0 opcode=113 target=LX/RefSecondHop;.stop()V"))
        check(!references.contains("depth=1 caller=LX/RefSecondHop;"))
        val upstreamRows = references.lines().filter { it.startsWith("push_refs_upstream_reference ") }
        check(upstreamRows.any { "caller=LX/RefCaller;.Ak5()V" in it && "branch=Ak5_callback" in it })
        check(upstreamRows.any { "caller=LX/RefCaller;.otherBranch()V" in it && "opcode=116" in it && "branch=other_entry" in it })
        for (kind in listOf("invoke", "type", "field", "signature", "field_declaration", "supertype"))
            check(upstreamRows.any { "kind=$kind " in it }) { kind }
        check(upstreamRows.none { "falseReads" in it || "7uAExtra" in it })
        check(listOf("PRIVATE", "token=", referenceSources[0].path).none { references.contains(it) })
        check(references.toByteArray(Charsets.UTF_8).size <= PushReferenceScan.REPORT_BYTES)
        val deadlineReferences = scanPushReferences(referenceSources, 0)
        check(deadlineReferences.contains("scan_complete=0 deadline_hit=1 reason=deadline"))
        check(deadlineReferences.contains("classes_scanned=0/0 class_percent=0 denominator=known_dex scope=provided_dex source_inventory_complete=0"))
        val missingReferences = scanPushReferences(referenceSources + DexScanSource("missing-fixture.dex", DexSourceKind.split))
        check(missingReferences.contains("scan_complete=0 deadline_hit=0 reason=source_or_parse_error"))
        check(missingReferences.contains("classes_scanned=5/5 class_percent=100 denominator=known_dex scope=provided_dex source_inventory_complete=0"))
        val archive = File(File(args[0]).parentFile, "references.zip")
        java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
            for ((index, file) in referenceSources.withIndex()) {
                zip.putNextEntry(java.util.zip.ZipEntry("nested/payload$index.DEX"))
                zip.write(File(file.path).readBytes()); zip.closeEntry()
            }
            zip.putNextEntry(java.util.zip.ZipEntry("classes.dex")); zip.write(byteArrayOf(0)); zip.closeEntry()
        }
        val brokenReferences = scanPushReferences(listOf(DexScanSource(archive.path, DexSourceKind.sourceDir)))
        check(brokenReferences.contains("reference_sites=7") && brokenReferences.contains("scan_complete=0"))
        check(brokenReferences.contains("category=read_or_parse_error") && brokenReferences.contains("classes_scanned=5/5"))
        // A method body with a truncated jumbo constant fails locally; later methods survive.
        val badBody = File(File(args[0]).parentFile, "reference-bad-body.dex")
        val badReferences = scanPushReferences(listOf(DexScanSource(badBody.path, DexSourceKind.sourceDir)))
        check(badReferences.contains("category=invalid_entries") && badReferences.contains("scan_complete=0"))
        check(badReferences.contains("caller=LX/RefCaller;.otherBranch()V"))
        val cappedReferences = PushReferenceScan().apply {
            sourcesTotal = 1; sourcesFinished.fill(1); dexFiles = 1
            classesTotal = 2; classesScanned = 2; hopClassesScanned = 2
        }
        repeat(2500) { cappedReferences.singleton.add("push_refs_singleton_reference caller=LX/C$it;.a()V") }
        repeat(140) { cappedReferences.recordInvoke("source=0 dex=1", "LX/C;.a()V", "LX/H$it;.a()V", it, 113) }
        val capReferences = cappedReferences.report()
        check(capReferences.contains("push_refs_singleton_v1920 scan_complete=0"))
        check(capReferences.contains("row_cap") && capReferences.contains("output_budget") && capReferences.contains("one_hop_target_cap"))
        check(capReferences.contains("targets_dropped=12"))
        check(capReferences.contains("push_refs_upstream_v1920 scan_complete=1"))
        check(capReferences.toByteArray(Charsets.UTF_8).size <= PushReferenceScan.REPORT_BYTES)
        val longReferences = PushReferenceScan().apply { singleton.add("x".repeat(1537)) }.report()
        check(longReferences.contains("line_byte_cap") && longReferences.contains("lines_omitted=1"))
        println("PASS 1.9.14 singleton sget case matching/exclusions, 7UA entry references, cross-DEX one hop, all ZIP DEX, independent budgets, completeness, failures and privacy")

        val attachSources = listOf("callers", "definitions").map {
            DexScanSource(File(File(args[0]).parentFile, "attach-$it.dex").path, DexSourceKind.sourceDir)
        }
        val attachScan = AttachUpstreamScan().apply { sourcesTotal = attachSources.size }
        val attachXrefs = CallerXrefScan(emptySet(), attachUpstreamProbe = attachScan)
        for (pass in 0..2) {
            attachScan.pass = pass
            for ((index, file) in attachSources.withIndex()) {
                val meta = DexSourceMetadata().also { it.sourceIndex = index; it.dexIndex = 1 }
                val result = parseDexBytes(File(file.path).readBytes(), LinkedHashMap(), System.currentTimeMillis() + 5000,
                    LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), attachXrefs, meta)
                check(!result.second && meta.skippedEntries == 0L) { "attach pass=$pass file=$index skipped=${meta.skippedEntries}" }
                attachScan.sourcesFinished[pass]++
            }
        }
        val allAttachRows = (attachScan.attachRoots.values + attachScan.upstreamRoots.values + listOf(attachScan.handleRelease, attachScan.modelJson, attachScan.registrations)).joinToString("\n") { it.render(1000000).first } + AttachUpstreamScan.lanes.joinToString("\n") {
            attachScan.references.getValue(it).render(1000000).first + attachScan.dumps.getValue(it).render(1000000).first +
                attachScan.resolutions.getValue(it).render(1000000).first + attachScan.details.getValue(it).render(1000000).first
        }
        for (kind in listOf("handler_invoke", "model_new", "model_constructor", "json_model_factory", "json_model_builder",
                "callback_invoke", "callback_definition", "callback_registration", "upstream_invoke", "upstream_definition",
                "release_definition", "release_invoke"))
            check(allAttachRows.contains("kind=$kind ")) { kind }
        for (fragment in listOf("requested=LX/73x; resolved=LX/73x;", "case_sensitive=1",
                "requested=" + AttachUpstreamScan.HANDLER + ".Ak5(Lcom/facebook/push/PushInfraMetaData;Ljava/lang/String;Lorg/json/JSONObject;)V",
                "origin=parameter:0", "origin=parameter:1", "origin=invoke_result:", "origin=new_instance:",
                "caller=LX/5uF;.run()V", "target=LX/bGh;.A04()V", "target=LX/3u8;.A06()V",
                "kind=scheduling_definition", "kind=scheduling_invoke", "kind=release_invoke",
                "field=LX/5v1;.a01:", "branch_pc=8", "target=LX/6LY;.schedule(",
                "caller=LX/Incoming;.upstream()V", "target=" + AttachUpstreamScan.A02,
                "target=LX/6V0;.<init>(Ljava/lang/Object;)V", "JsonObject->LX/6V0;",
                "caller=LX/PushParser;.erased(", "target=LX/Registry;.unregister("))
            check(allAttachRows.contains(fragment)) { fragment }
        for (forbidden in listOf("PRIVATE", "caller=LX/Decoy;", "target=LX/ThirdHop;", "target=LX/Decoy;.unrelated",
                "LX/73X;", "CheckoutCardHandOff", "resolved=LX/Unrelated;.Ak5", "case_sensitive=0"))
            check(!allAttachRows.contains(forbidden)) { forbidden }
        val ak5Rows = allAttachRows.lineSequence().filter { " lane=ak5 " in it }.joinToString("\n")
        check(ak5Rows.lineSequence().any { "attach_push_invoke" in it && ".Ak5(" in it && "target=" + AttachUpstreamScan.A06 in it })
        check(!ak5Rows.contains(".Ak5()V") && !ak5Rows.contains(".ak5("))
        check(!ak5Rows.contains("Lcom/google/gson/JsonObject;") && !ak5Rows.contains("LX/Unrelated;") && !ak5Rows.contains("Lother/Pushinframetadata;"))
        check(allAttachRows.lineSequence().any { "attach_push_argument" in it && "caller=LX/6LX;.A6S(" in it && "arg=1" in it && "origin=parameter:1" in it })
        check(attachXrefs.pushOrigin.report(false, true).contains("found=0")) // independent parser branch
        val attachReport = scanAttachUpstream(attachSources + attachSources)
        check(attachReport.contains("acquisition_complete=1") && attachReport.contains("class_percent=100")) { attachReport }
        check(attachReport.contains("sources_completed=2/2") && attachReport.contains("hop_sources_completed=2/2"))
        check(attachReport.toByteArray(Charsets.UTF_8).size <= AttachUpstreamScan.REPORT_BYTES)
        check(!attachReport.contains("PRIVATE"))
        val attachDeadline = scanAttachUpstream(attachSources, 0)
        check(attachDeadline.contains("scan_complete=0 deadline_hit=1 reason=deadline"))
        check(attachDeadline.contains("source_inventory_complete=0"))
        val attachMissing = scanAttachUpstream(attachSources + DexScanSource("missing-attach.dex", DexSourceKind.split))
        check(attachMissing.contains("category=source_unreadable") && attachMissing.contains("scan_complete=0"))
        check(attachMissing.contains("source_inventory_complete=0") && attachMissing.contains("reason=source_or_parse_error"))
        val attachZip = File(File(args[0]).parentFile, "attach.zip")
        java.util.zip.ZipOutputStream(attachZip.outputStream()).use { zip ->
            for ((index, file) in attachSources.withIndex()) {
                zip.putNextEntry(java.util.zip.ZipEntry("nested/payload$index.DEX"))
                zip.write(File(file.path).readBytes()); zip.closeEntry()
            }
            zip.putNextEntry(java.util.zip.ZipEntry("broken.dex")); zip.write(byteArrayOf(0)); zip.closeEntry()
        }
        val attachBroken = scanAttachUpstream(listOf(DexScanSource(attachZip.path, DexSourceKind.sourceDir)))
        check(attachBroken.contains("category=read_or_parse_error") && attachBroken.contains("scan_complete=0"))
        check(attachBroken.contains("kind=handler_invoke"))
        // Body corruption in an unselected DEX must not enter acquisition.
        val attachBadBody = scanAttachUpstream(listOf(DexScanSource(badBody.path, DexSourceKind.sourceDir)))
        check(attachBadBody.contains("selected_dex=0") && attachBadBody.contains("scan_complete=0"))
        check(!attachBadBody.contains("category=invalid_entries"))
        val attachCaps = AttachUpstreamScan().apply {
            sourcesTotal = 1; sourcesFinished.fill(1); dexFiles = 1
            classesTotal = 2; classesScanned.fill(2); pass = 1
        }
        check(attachCaps.report().contains("attach_push_ak5_v1920 scan_complete=1"))
        repeat(2500) { attachCaps.references.getValue("ak5").add("attach_push_reference caller=LX/C$it;.run()V") }
        attachCaps.dumps.getValue("ak5").add("界".repeat(513))
        repeat(140) { attachCaps.recordInvoke("a06", "source=0 dex=1", "LX/C;.run()V", AttachUpstreamScan.HANDLER + ".A$it()V", it, 113) }
        val attachCapReport = attachCaps.report()
        check(attachCapReport.contains("attach_push_ak5_v1920 scan_complete=0"))
        check(attachCapReport.contains("row_cap") && attachCapReport.contains("line_byte_cap") && attachCapReport.contains("output_budget"))
        check(attachCapReport.contains("one_hop_target_cap") && attachCapReport.contains("targets_dropped=12"))
        check(attachCapReport.contains("attach_push_attach_v1920 scan_complete=1"))
        check(attachCapReport.toByteArray(Charsets.UTF_8).size <= AttachUpstreamScan.REPORT_BYTES)
        val floodSource = DexScanSource(File(File(args[0]).parentFile, "attach-flood.dex").path, DexSourceKind.sourceDir)
        val floodReport = scanAttachUpstream(listOf(floodSource) + attachSources)
        for (lane in listOf("a06", "ak5", "73x")) {
            val rows = floodReport.lineSequence().filter { " lane=$lane " in it }.joinToString("\n")
            check(!rows.contains("LX/dHp;") && !rows.contains("LX/Flood;") && !rows.contains("LX/GenericRegistry;")) { rows }
        }
        for (kind in listOf("handler_invoke", "model_new", "model_constructor", "json_model_factory", "callback_invoke"))
            check(floodReport.contains("kind=$kind ")) { kind }
        check(AttachUpstreamScan.lanes.zipWithNext().all { (first, second) ->
            floodReport.indexOf("attach_push_${first}_v1920") < floodReport.indexOf("attach_push_${second}_v1920")
        })
        check(floodReport.toByteArray(Charsets.UTF_8).size <= AttachUpstreamScan.REPORT_BYTES)
        check(!floodReport.contains("PRIVATE") && !floodReport.contains("LX/Flood;") && !floodReport.contains("CheckoutCardHandOff"))
        for (key in listOf("field=LX/5v1;.a01:", "kind=release_definition", "kind=release_invoke", "kind=upstream_invoke", "JsonObject->LX/6V0;"))
            check(floodReport.contains(key)) { key + "\n" + floodReport }
        // Completed attachPriority rows survive a later exhausted caller/hop pass.
        val attachPriority = AttachUpstreamScan("5v1").apply { pass = 0; sourcesTotal = 1 }
        val priorityRefs = CallerXrefScan(emptySet(), attachUpstreamProbe = attachPriority)
        parseDexBytes(File(attachSources[1].path).readBytes(), LinkedHashMap(), System.currentTimeMillis() + 5000,
            LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), priorityRefs, DexSourceMetadata())
        attachPriority.deadlineHit = true
        val priorityReport = attachPriority.report()
        check(priorityReport.contains("deadline_hit=1") && priorityReport.contains("field=LX/5v1;.a01:"))
        check(priorityReport.contains("kind=release_definition") && priorityReport.contains("lines_omitted="))
        check(attachScan.targets.getValue("ak5").isEmpty())
        check(attachScan.targets.getValue("a06").none { "FirstHop" in it })
        val lateInventory = AttachUpstreamScan("a06").apply { pass = 1; sourcesTotal = 1; inventoryComplete = false }
        val lateRefs = CallerXrefScan(emptySet(), attachUpstreamProbe = lateInventory)
        val lateMeta = DexSourceMetadata().also { it.sourceIndex = 9; it.dexIndex = 1 }
        val lateResult = parseDexBytes(File(attachSources.first().path).readBytes(), LinkedHashMap(), System.currentTimeMillis() + 5000,
            LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), lateRefs, lateMeta)
        check(!lateResult.second && lateMeta.skippedEntries == 0L)
        check(lateInventory.classesTotal > 0 && lateInventory.classesScanned[1] == lateInventory.classesTotal)
        check(lateInventory.report().contains("class_percent=100") && lateInventory.report().contains("source_inventory_complete=0"))
        check(attachCapReport.contains("attach_push_73x_v1920 scan_complete=1"))
        println("PASS 1.9.20 2781-site generic DHP flood excludes unrelated Aura expansion, retains independent A06/Ak5/73x rows first, case-sensitive Aura/73x matching, A02/6V0 upstream, 6LX field suppression and reserved release details")
        println("PASS 1.9.20 actual Kotlin Aura/attach exact references and argument types, provenance, cross-DEX one hop, privacy, deadlines, ZIP failures and independent caps")


        // Two unrelated DEX files contain huge bodies and target type references,
        // but no target definitions. Only the inventoried target DEX is scanned.
        val targetBytes = File(File(args[0]).parentFile, "attach-all.dex").readBytes()
        val noiseBytes = File(File(args[0]).parentFile, "target-noise.dex").readBytes()
        val targetClasses = java.nio.ByteBuffer.wrap(targetBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(96)
        for (targetIndex in listOf(3, 5)) {
            val archive = File(File(args[0]).parentFile, "selected-$targetIndex.zip")
            java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
                for (index in 1..targetIndex) {
                    // Uppercase/nested names are also retained by the production path.
                    zip.putNextEntry(java.util.zip.ZipEntry(if (index == targetIndex) "nested/target.DEX" else "classes$index.dex"))
                    zip.write(if (index == targetIndex) targetBytes else noiseBytes); zip.closeEntry()
                }
            }
            val sources = listOf(DexScanSource(archive.path, DexSourceKind.sourceDir))
            val inventory = inventoryTargetDex(sources + sources)
            check(inventory.complete && inventory.errors == 0L && inventory.dexFiles == targetIndex)
            check(inventory.sources.single().targetDex == mapOf(targetIndex to targetClasses.toLong()))
            val selectedReport = scanAttachUpstream(sources, inventory = inventory)
            val coverage = selectedReport.lineSequence().filter { it.startsWith("attach_push_coverage_") }.toList()
            check(coverage.size == 7 && coverage.all {
                "classes_scanned=$targetClasses/$targetClasses class_percent=100 denominator=target_dex scope=target_dex" in it &&
                    "dex_files=1 errors=0 acquisition_complete=1" in it
            }) { selectedReport }
            check(!selectedReport.contains("PRIVATE") && !selectedReport.contains("LX/Noise"))
            check(selectedReport.lineSequence().filter { it.startsWith("attach_push_reference ") }.all { "dex=$targetIndex " in it })
            for ((lane, needle) in listOf("ak5" to "kind=callback_registration", "a02" to "kind=upstream_invoke",
                    "6v0" to "target=LX/6V0;.A00(Lcom/google/gson/JsonObject;)LX/6V0;",
                    "5v1" to "caller=LX/5v1;.close()V")) {
                check(selectedReport.lineSequence().any { "lane=$lane " in it && needle in it }) { "$lane $needle\n$selectedReport" }
            }
            check(selectedReport.lineSequence().any {
                "kind=callback_registration" in it && "caller=LX/OnlyRegistration;.register(" in it
            }) { selectedReport }
            for (method in listOf("<init>", "detach", "close", "work")) check(selectedReport.lineSequence().any {
                it.startsWith("attach_push_method lane=5v1 ") && "caller=LX/5v1;.$method(" in it
            }) { method }
            check(selectedReport.toByteArray(Charsets.UTF_8).size <= AttachUpstreamScan.REPORT_BYTES)
            val changed = TargetDexInventory().apply {
                this.sources.add(inventory.sources.single().copy(targetDex = mapOf(targetIndex to targetClasses + 1L)))
            }
            val changedReport = scanAttachLane(changed, "5v1", 5000)
            check(changedReport.contains("classes_scanned=0/${targetClasses + 1}"))
            check(changedReport.contains("category=read_or_parse_error") && changedReport.contains("scan_complete=0"))
            // A spent clock for one question does not consume a subsequent lane's budget.
            val expiredLane = scanAttachLane(inventory, "ak5", 0)
            check(expiredLane.contains("classes_scanned=0/$targetClasses") && expiredLane.contains("deadline_hit=1"))
            val freshLane = scanAttachLane(inventory, "5v1", 5000)
            check(freshLane.contains("acquisition_complete=1") && freshLane.contains("caller=LX/5v1;.close()V"))
            val (meta, full, _) = scanDexMethods(sources, ArrayList(), LinkedHashMap())
            check(meta.contains("dex_parsed=1") && meta.contains("scope=target_dex") && meta.contains("dex_entries=$targetIndex"))
            for (line in full.lineSequence().filter { "_coverage" in it }) {
                check("scope=target_dex" in line && "classes_scanned=$targetClasses/$targetClasses" in line) { line }
            }
            check(!full.contains("LX/Noise") && !full.contains("PRIVATE"))
            check((meta + full).toByteArray(Charsets.UTF_8).size <= NotificationChecks.PRESENCE_CANDIDATE_MAX_BYTES)
        }
        val rawTarget = File(File(args[0]).parentFile, "target-raw.DEX").apply { writeBytes(targetBytes) }
        val rawReport = scanDexMethods(listOf(DexScanSource(rawTarget.path, DexSourceKind.sourceDir)), ArrayList(), LinkedHashMap())
        check(rawReport.first.contains("sources=1/1 dex_parsed=1") && rawReport.first.contains("errors=0"))
        val noTargets = inventoryTargetDex(listOf(DexScanSource(File(File(args[0]).parentFile, "target-noise.dex").path, DexSourceKind.sourceDir)))
        check(noTargets.complete && noTargets.sources.isEmpty()) // no fallback to all DEX
        val noTargetReport = scanAttachUpstream(emptyList(), inventory = noTargets)
        check(noTargetReport.contains("classes_scanned=0/0") && noTargetReport.contains("scan_complete=0"))
        val outputFlood = AttachUpstreamScan().apply {
            sourcesTotal = 1; sourcesFinished.fill(1); dexFiles = 1
            classesTotal = 1; classesScanned.fill(1)
        }
        for (lane in AttachUpstreamScan.lanes) repeat(2100) {
            outputFlood.references.getValue(lane).add("attach_push_reference lane=$lane caller=LX/F$it;.call()V " + "x".repeat(1000))
            outputFlood.dumps.getValue(lane).add("attach_push_invoke lane=$lane caller=LX/F$it;.call()V " + "x".repeat(1000))
        }
        outputFlood.details.getValue("5v1").add("attach_push_method lane=5v1 caller=LX/5v1;.close()V")
        outputFlood.dump("5v1", "LX/5v1;.close()V", "attach_push_invoke lane=5v1 caller=LX/5v1;.close()V target=LX/Registry;.unregister()V")
        val outputFloodReport = outputFlood.report()
        check(outputFloodReport.contains("attach_push_method lane=5v1 caller=LX/5v1;.close()V"))
        check(outputFloodReport.contains("target=LX/Registry;.unregister()V"))
        check(outputFloodReport.contains("row_cap") && outputFloodReport.toByteArray().size <= AttachUpstreamScan.REPORT_BYTES)
        val maximumReports = AttachUpstreamScan.lanes.joinToString("") { active ->
            val scan = AttachUpstreamScan(active).apply {
                sourcesTotal = 99; sourcesFinished.fill(99); classesTotal = 9999999; classesScanned.fill(classesTotal)
                dexFiles = 999; errors = 999; deadlineHit = true
            }
            val pools = scan.references.values + scan.dumps.values + scan.details.values + scan.resolutions.values +
                scan.attachRoots.values + scan.upstreamRoots.values + listOf(scan.handleRelease, scan.modelJson, scan.registrations, scan.failures)
            for (pool in pools) repeat(2100) { pool.add("r$it " + "x".repeat(75)) }
            scan.report()
        }
        // Reserve the bounded inventory summary in addition to all seven lane reports.
        check(maximumReports.toByteArray().size + 2600 <= AttachUpstreamScan.REPORT_BYTES) { maximumReports.toByteArray().size }
        println("PASS 1.9.20 target DEX 3/5 inventory, type-only exclusion, honest scoped denominators, independent clocks, Ak5 registration/A02/6V0/5v1 priority evidence, release reservation and production scope")

        val flowScan = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        val flowXrefs = ArrayList<XrefCandidate>()
        for ((index, file) in listOf("notif-flow-callers.dex", "notif-flow.dex").withIndex()) {
            val bytes = java.io.File(java.io.File(args[0]).parentFile, file).readBytes()
            val meta = DexSourceMetadata()
            val parsed = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), flowXrefs, LinkedHashMap(), flowScan, meta)
            check(!parsed.second && meta.skippedEntries == 0L)
            if (index == 0) {
                val partial = flowScan.notificationFlow.report(false, false)
                check(partial.contains("owner=LX/29F; observed=0"))
                check(partial.contains("notif_flow_caller caller=LX/FlowCaller;"))
            }
        }
        check(flowXrefs.isEmpty())
        val flowReport = flowScan.notificationFlow.report(false, true)
        check(flowReport.startsWith("method_dump notif_flow_v1 found="))
        check(flowReport.contains("read_only=1 values=0 content=0 guest_invocation=0"))
        check(flowReport.contains("scan_complete=1 deadline_hit=0"))
        for (owner in notificationFlowClasses) {
            check(flowReport.contains("notif_flow_control owner=$owner observed=1 fields=3 constructors=2 emits=" +
                if (owner == NotificationFlowScan.flowOwner) "3" else "0"))
            check(flowReport.contains("notif_flow_field $owner.A00:Ljava/lang/Object; access=9 static=1"))
            check(flowReport.contains("notif_flow_field $owner.A01:I access=1 static=0"))
            check(flowReport.contains("notif_flow_field $owner.A02:[Ljava/lang/String; access=1 static=0"))
            check(flowReport.contains("notif_flow_signature $owner.<init>()V access=1 code=1 kind=constructor"))
            if (owner != NotificationFlowScan.flowOwner)
                check(flowReport.contains("notif_flow_signature $owner.<init>(Ljava/lang/String;I)V access=1 code=1 kind=constructor"))
        }
        for (signature in listOf("<init>(LX/4sB;)V", "emit(Ljava/lang/Object;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;",
                "emit(LX/73x;)V", "emit(LX/73x;)Ljava/lang/Object;"))
            check(flowReport.contains("notif_flow_signature LX/29F;.$signature access=1 code="))
        check(flowReport.contains("emit(LX/73x;)Ljava/lang/Object; access=1 code=0 kind=emit"))
        for (target in listOf("Ljava/util/Objects;.requireNonNull(Ljava/lang/Object;)Ljava/lang/Object;",
                "LX/6gB;.A00(LX/6gJ;)V", "Landroid/app/Notification\$Builder;.build()Landroid/app/Notification;",
                "Lkotlin/Helper;.suspendCall()Ljava/lang/Object;"))
            check(flowReport.lines().any { it.startsWith("notif_flow_invoke caller=LX/29F;.emit(") && it.endsWith("target=$target") })
        for (caller in listOf("LX/FlowCaller;.create()V", "LX/FlowCaller;.late()V", "Landroidx/FlowBridge;.call()V"))
            check(flowReport.contains("notif_flow_caller caller=$caller"))
        check(flowReport.lines().count { it.startsWith("notif_flow_caller ") } == 5)
        for (bad in listOf("PRIVATE_", "token=", "hatch://", "wrongOwner", "wrongOpcode", "typeOnly", "Lookalike",
                "ExcludedBody", "Ltop/niunaijun/", "otherMethod", "emitOther", "<clinit>"))
            check(!flowReport.contains(bad)) { bad }
        check(flowReport.toByteArray().size <= 9500)
        check(Regex("probe_lane invoke retained=256 lines_omitted=[1-9]").containsMatchIn(flowReport))
        val emptyFlow = expired.notificationFlow.report(true, false)
        check(emptyFlow.contains("found=0") && emptyFlow.contains("scan_complete=0 deadline_hit=1"))
        for (owner in notificationFlowClasses) check(emptyFlow.contains("owner=$owner observed=0"))
        val protectedFlow = flowReport
        val exportFlow = budgetPresenceSection(protectedFlow + "tail\n".repeat(20000))
        check(exportFlow.startsWith(protectedFlow) && exportFlow.toByteArray().size <= 58000)
        // Saturate every lane/owner to check aggregate reservations, not only small fixtures.
        val saturatedFlow = NotificationFlowScan()
        for (owner in notificationFlowClasses) {
            val entry = saturatedFlow.entry(owner)
            for (i in 0..300) {
                val longName = "A" + "a".repeat(100) + i
                entry.rows.add("field", "notif_flow_field $owner.$longName:I access=1 static=0")
                entry.method("$owner.<init>(L${longName};)V", "<init>", 1, true)
                if (entry.flow) {
                    entry.method("$owner.emit(L${longName};)V", "emit", 1, true)
                    entry.call("$owner.emit()V", "LX/$longName;.call()V", i, 110)
                    entry.caller("LX/$longName;.call()V", "$owner.emit()V", 1, i, 110)
                }
            }
        }
        val saturatedReport = saturatedFlow.report(false, true)
        check(saturatedReport.toByteArray().size <= 9500)
        val reserved = saturatedReport
        check(budgetPresenceSection(reserved + "tail\n".repeat(20000)).startsWith(reserved))
        fun reserve(section: String, bytes: Int): String {
            val room = bytes - section.toByteArray().size
            check(room >= 0)
            return section + "\n".repeat(room)
        }
        val fullReservations = reserve(saturatedReport, 9500)
        check(budgetPresenceSection(fullReservations + "tail\n".repeat(20000)).startsWith(fullReservations))
        println("PASS 1.9.0 static flow/model fields, constructors, emit overloads/invokes, cross-DEX callers, privacy, caps and priority")

        val sourceScan = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        val sourceXrefs = ArrayList<XrefCandidate>()
        for ((index, file) in listOf("notif-source-callers.dex", "notif-source.dex").withIndex()) {
            val bytes = File(File(args[0]).parentFile, file).readBytes()
            val meta = DexSourceMetadata()
            val parsed = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), sourceXrefs, LinkedHashMap(), sourceScan, meta)
            check(!parsed.second && meta.skippedEntries == 0L)
            if (index == 0) {
                val partial = sourceScan.notificationSource.report(false, false)
                check(partial.contains("owner=LX/2Ax; observed=0"))
                check(partial.contains("notif_source_caller caller=LX/SourceCaller;"))
            }
        }
        check(sourceXrefs.isEmpty())
        val sourceReport = sourceScan.notificationSource.report(false, true)
        check(sourceReport.startsWith("method_dump notif_source_v1 found="))
        check(sourceReport.contains("read_only=1 values=0 content=0 guest_invocation=0"))
        check(sourceReport.contains("scan_complete=1 deadline_hit=0"))
        for (owner in NotificationSourceScan.sources) {
            check(sourceReport.contains("owner=$owner observed=1 fields=3 constructors=2 methods=2"))
            check(sourceReport.contains("notif_source_field $owner.A00:Ljava/lang/Object; access=9 static=1"))
            check(sourceReport.contains("notif_source_field $owner.A01:I access=1 static=0"))
            check(sourceReport.contains("notif_source_field $owner.A02:[Ljava/lang/String; access=1 static=0"))
            check(sourceReport.contains("notif_source_signature $owner.<init>()V access=1 code=1 kind=constructor"))
            check(sourceReport.contains("notif_source_signature $owner.<init>(Ljava/lang/String;)V access=1 code=1 kind=constructor"))
            check(sourceReport.contains("notif_source_signature $owner.invoke()V access=1 code=0 kind=method"))
            check(sourceReport.lines().any { it.startsWith("notif_source_invoke caller=$owner.") && it.endsWith("target=Lkotlin/Helper;.late()Ljava/lang/Object;") })
        }
        for (owner in NotificationSourceScan.models) {
            check(sourceReport.contains("target=$owner.<init>()V"))
            check(sourceReport.contains("target=$owner.<init>(Ljava/lang/String;I)V"))
            check(!sourceReport.contains("target=$owner.other()V"))
        }
        check(sourceReport.lines().count { it.startsWith("notif_source_caller ") } == 13)
        for (bad in listOf("PRIVATE", "token=", "hatch://", "wrongOpcode", "wrongOwner", "typeOnly", "Lookalike", "Ltop/niunaijun/"))
            check(!sourceReport.contains(bad)) { bad }
        check(Regex("probe_lane invoke retained=256 lines_omitted=[1-9]").containsMatchIn(sourceReport))
        val emptySource = expired.notificationSource.report(true, false)
        check(emptySource.contains("found=0") && emptySource.contains("scan_complete=0 deadline_hit=1"))
        for (owner in NotificationSourceScan.owners) check(emptySource.contains("owner=$owner observed=0"))
        val saturatedSource = NotificationSourceScan()
        for (owner in NotificationSourceScan.owners) {
            val entry = saturatedSource.entry(owner)
            for (i in 0..300) {
                val name = "A" + "a".repeat(100) + i
                entry.caller("LX/$name;.call()V", "$owner.<init>()V", 1, i, 112)
                if (entry.source) {
                    entry.rows.add("field", "notif_source_field $owner.$name:I access=1 static=0")
                    entry.method("$owner.<init>(L$name;)V", "<init>", 1, true)
                    entry.method("$owner.$name()V", name, 1, true)
                    entry.call("$owner.invoke()V", "LX/$name;.call()V", i, 110)
                }
            }
        }
        val saturatedSourceReport = saturatedSource.report(false, true)
        check(saturatedSourceReport.toByteArray().size <= 13000)
        val sourceReservations = reserve(saturatedSourceReport, 13000) + fullReservations
        check(budgetPresenceSection(sourceReservations + "tail\n".repeat(20000)).startsWith(sourceReservations))
        println("PASS 1.9.1 source fields/constructors/invokes/callers, exact model constructors, cross-DEX, payloads, privacy, caps and first reservation")

        val pushScan = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        val pushXrefs = ArrayList<XrefCandidate>()
        val pushOwner = PushHandlerScan.owner
        for ((index, file) in listOf("push-handler-callers.dex", "push-handler.dex").withIndex()) {
            val bytes = File(File(args[0]).parentFile, file).readBytes()
            val meta = DexSourceMetadata()
            val result = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), pushXrefs, LinkedHashMap(), pushScan, meta)
            check(!result.second && meta.skippedEntries == 0L)
            if (index == 0) {
                val partial = pushScan.pushHandler.report(false, false)
                check(partial.contains("owner=$pushOwner observed=0"))
                check(partial.contains("push_handler_caller caller=LX/PushCaller;"))
            }
        }
        check(pushXrefs.isEmpty())
        val pushReport = pushScan.pushHandler.report(false, true)
        check(pushReport.startsWith("method_dump push_handler_v1 found="))
        check(pushReport.contains("read_only=1 values=0 content=0 guest_invocation=0"))
        check(pushReport.contains("scan_complete=1 deadline_hit=0"))
        check(pushReport.contains("owner=$pushOwner observed=1 fields=3 constructors=2 methods=5"))
        for ((field, type, access, static) in listOf(listOf("A00", "Ljava/lang/Object;", "9", "1"),
                listOf("A01", "I", "1", "0"), listOf("A02", "[Ljava/lang/String;", "1", "0")))
            check(pushReport.contains("push_handler_field $pushOwner.$field:$type access=$access static=$static"))
        for (signature in listOf("<init>()V", "<init>(Ljava/lang/String;)V", "<clinit>()V",
                "handle(Ljava/lang/String;)V", "handle(Ljava/lang/String;)Ljava/lang/Object;", "abstractCall()V", "payloadOnly()V"))
            check(pushReport.contains("push_handler_signature $pushOwner.$signature ")) { signature }
        check(pushReport.contains("abstractCall()V access=1025 code=0 kind=method"))
        for (target in listOf("Lkotlin/Helper;.late()Ljava/lang/Object;", "dynamic_call_site:0", "dynamic_call_site:1"))
            check(pushReport.lines().any { it.startsWith("push_handler_invoke ") && it.endsWith("target=$target") })
        check(pushScan.pushHandler.invokes == 329L)
        check(pushScan.pushHandler.strings == 329L)
        check(pushScan.pushHandler.callSites == 669L)
        check(pushReport.lines().count { it.startsWith("push_handler_caller ") } == 7)
        check(pushReport.contains("push_handler_caller caller=Landroidx/PushBridge;"))
        val categories = setOf("empty", "credential", "uri", "address", "notification", "push", "message", "conversation", "other")
        check(pushReport.lines().filter { it.startsWith("push_handler_string ") }
            .map { it.substringAfter(" category=") }.toSet() == categories)
        check(PushHandlerScan.stringCategory("message".repeat(1000)) == "other")
        for (bad in listOf("PRIVATE", "private.example", "token=", "hatch://", "Lookalike",
                "wrongOwner", "wrongOpcode", "typeOnly", "Ltop/niunaijun/")) check(!pushReport.contains(bad)) { bad }
        check(pushReport.lines().none { (it.startsWith("push_handler_invoke ") || it.startsWith("push_handler_string ")) && "payloadOnly" in it })
        check(Regex("probe_lane invoke retained=256 lines_omitted=[1-9]").containsMatchIn(pushReport))
        check(Regex("probe_lane string retained=256 lines_omitted=[1-9]").containsMatchIn(pushReport))
        val damaged = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        val damagedMeta = DexSourceMetadata()
        val damagedBytes = File(File(args[0]).parentFile, "push-handler-malformed.dex").readBytes()
        val damagedResult = parseDexBytes(damagedBytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
            LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), damaged, damagedMeta)
        check(!damagedResult.second && damagedMeta.skippedEntries > 0L)
        check(damaged.pushHandler.report(false, false).contains("handle(Ljava/lang/String;)Ljava/lang/Object;"))
        check(damaged.pushHandler.strings == 0L)
        val expiredPush = CallerXrefScan(leaseStringTargets, legacyProbes = true)
        check(parseDexBytes(damagedBytes, LinkedHashMap(), 0L, LinkedHashSet(), LongArray(3),
            ArrayList(), LinkedHashMap(), expiredPush, DexSourceMetadata()).second)
        val emptyPush = expiredPush.pushHandler.report(true, false)
        check(emptyPush.contains("found=0") && emptyPush.contains("scan_complete=0 deadline_hit=1"))
        check(emptyPush.contains("owner=$pushOwner observed=0"))
        val saturatedPush = PushHandlerScan()
        for (i in 0..300) {
            val name = "A" + "a".repeat(100) + i
            saturatedPush.rows.add("field", "push_handler_field $pushOwner.$name:I access=1 static=0")
            saturatedPush.method("$pushOwner.<init>(L$name;)V", "<init>", 1, true)
            saturatedPush.method("$pushOwner.$name()V", name, 1, true)
            saturatedPush.call("$pushOwner.handle()V", "LX/$name;.call()V", i, 110)
            saturatedPush.caller("LX/$name;.call()V", "$pushOwner.handle()V", 1, i, 110)
            saturatedPush.constant("$pushOwner.handle()V", "PRIVATE_MESSAGE_BODY", i, 26)
        }
        val saturatedPushReport = saturatedPush.report(false, true)
        check(saturatedPushReport.toByteArray().size <= 13500)
        val pushReservations = reserve(saturatedPushReport, 13500) + sourceReservations
        check(budgetPresenceSection(pushReservations + "tail\n".repeat(20000)).startsWith(pushReservations))
        println("PASS 1.9.2 exact push handler fields/methods/invokes, cross-DEX callers, string categories, payloads, malformed recovery, deadlines, privacy and first reservation")

        val upstreamReservations = run {
            val upstreamScan = CallerXrefScan(leaseStringTargets, legacyProbes = true)
            val upstreamXrefs = ArrayList<XrefCandidate>()
            val upstreamOwner = PushUpstreamScan.owner
            for ((index, file) in listOf("push-upstream-callers.dex", "push-upstream.dex").withIndex()) {
                val bytes = File(File(args[0]).parentFile, file).readBytes()
                val meta = DexSourceMetadata()
                val result = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                    LinkedHashSet(), LongArray(3), upstreamXrefs, LinkedHashMap(), upstreamScan, meta)
                check(!result.second && meta.skippedEntries == 0L)
                if (index == 0) {
                    val partial = upstreamScan.pushUpstream.report(false, false)
                    check(partial.contains("owner=$upstreamOwner observed=0"))
                    check(partial.contains("push_upstream_caller caller=LX/PushCaller;"))
                }
            }
            check(upstreamXrefs.isEmpty())
            val upstreamReport = upstreamScan.pushUpstream.report(false, true)
            check(upstreamReport.startsWith("method_dump push_upstream_v1 found="))
            check(upstreamReport.contains("read_only=1 values=0 content=0 guest_invocation=0"))
            check(upstreamReport.contains("scan_complete=1 deadline_hit=0"))
            check(upstreamReport.contains("owner=$upstreamOwner observed=1 fields=3 constructors=2 methods=5"))
            for ((field, type, access, static) in listOf(listOf("A00", "Ljava/lang/Object;", "9", "1"),
                    listOf("A01", "I", "1", "0"), listOf("A02", "[Ljava/lang/String;", "1", "0")))
                check(upstreamReport.contains("push_upstream_field $upstreamOwner.$field:$type access=$access static=$static"))
            for (signature in listOf("<init>()V", "<init>(Ljava/lang/String;)V", "<clinit>()V",
                    "handle(Ljava/lang/String;)V", "handle(Ljava/lang/String;)Ljava/lang/Object;", "abstractCall()V", "payloadOnly()V"))
                check(upstreamReport.contains("push_upstream_signature $upstreamOwner.$signature ")) { signature }
            check(upstreamReport.contains("abstractCall()V access=1025 code=0 kind=method"))
            for (target in listOf("Lkotlin/Helper;.late()Ljava/lang/Object;", "dynamic_call_site:0", "dynamic_call_site:1"))
                check(upstreamReport.lines().any { it.startsWith("push_upstream_invoke ") && it.endsWith("target=$target") })
            check(upstreamScan.pushUpstream.invokes == 329L)
            check(upstreamScan.pushUpstream.strings == 329L)
            check(upstreamScan.pushUpstream.callSites == 669L)
            check(upstreamReport.lines().count { it.startsWith("push_upstream_caller ") } == 7)
            check(upstreamReport.contains("push_upstream_caller caller=Landroidx/PushBridge;"))
            val upstreamCategories = setOf("empty", "credential", "uri", "address", "notification", "push", "message", "conversation", "other")
            check(upstreamReport.lines().filter { it.startsWith("push_upstream_string ") }
                .map { it.substringAfter(" category=") }.toSet() == upstreamCategories)
            check(PushUpstreamScan.stringCategory("message".repeat(1000)) == "other")
            for (bad in listOf("PRIVATE", "private.example", "token=", "hatch://", "Lookalike",
                    "wrongOwner", "wrongOpcode", "typeOnly", "Ltop/niunaijun/")) check(!upstreamReport.contains(bad)) { bad }
            check(upstreamReport.lines().none { (it.startsWith("push_upstream_invoke ") || it.startsWith("push_upstream_string ")) && "payloadOnly" in it })
            check(Regex("probe_lane invoke retained=256 lines_omitted=[1-9]").containsMatchIn(upstreamReport))
            check(Regex("probe_lane string retained=256 lines_omitted=[1-9]").containsMatchIn(upstreamReport))
            val damagedUpstream = CallerXrefScan(leaseStringTargets, legacyProbes = true)
            val damagedUpstreamMeta = DexSourceMetadata()
            val damagedUpstreamBytes = File(File(args[0]).parentFile, "push-upstream-malformed.dex").readBytes()
            val damagedUpstreamResult = parseDexBytes(damagedUpstreamBytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), damagedUpstream, damagedUpstreamMeta)
            check(!damagedUpstreamResult.second && damagedUpstreamMeta.skippedEntries > 0L)
            check(damagedUpstream.pushUpstream.report(false, false).contains("handle(Ljava/lang/String;)Ljava/lang/Object;"))
            check(damagedUpstream.pushUpstream.strings == 0L)
            val expiredUpstream = CallerXrefScan(leaseStringTargets, legacyProbes = true)
            check(parseDexBytes(damagedUpstreamBytes, LinkedHashMap(), 0L, LinkedHashSet(), LongArray(3),
                ArrayList(), LinkedHashMap(), expiredUpstream, DexSourceMetadata()).second)
            val emptyUpstream = expiredUpstream.pushUpstream.report(true, false)
            check(emptyUpstream.contains("found=0") && emptyUpstream.contains("scan_complete=0 deadline_hit=1"))
            check(emptyUpstream.contains("owner=$upstreamOwner observed=0"))
            val saturatedUpstream = PushUpstreamScan()
            for (i in 0..300) {
                val name = "A" + "a".repeat(100) + i
                saturatedUpstream.rows.add("field", "push_upstream_field $upstreamOwner.$name:I access=1 static=0")
                saturatedUpstream.method("$upstreamOwner.<init>(L$name;)V", "<init>", 1, true)
                saturatedUpstream.method("$upstreamOwner.$name()V", name, 1, true)
                saturatedUpstream.call("$upstreamOwner.handle()V", "LX/$name;.call()V", i, 110)
                saturatedUpstream.caller("LX/$name;.call()V", "$upstreamOwner.handle()V", 1, i, 110)
                saturatedUpstream.constant("$upstreamOwner.handle()V", "PRIVATE_MESSAGE_BODY", i, 26)
            }
            val saturatedUpstreamReport = saturatedUpstream.report(false, true)
            check(saturatedUpstreamReport.toByteArray().size <= 10000)
            val reservedUpstream = reserve(saturatedUpstreamReport, 10000) + pushReservations
            check(budgetPresenceSection(reservedUpstream + "tail\n".repeat(20000)).startsWith(reservedUpstream))
            println("PASS 1.9.3 exact upstream push fields/methods/invokes, cross-DEX callers, string categories, payloads, malformed recovery, deadlines, privacy and bounded reservation")
            reservedUpstream
        }

        run {
            // Reproduce the device's upstream edge in the SAME DEX as the
            // origin definition, so a working upstream lane cannot mask a miss.
            for (spelling in listOf("LX/5uf;", "LX.5uf;", "X/5uf", "X.5uf",
                    "LX/5uF;", "LX/5Uf;", "Lx/5uf;", "Lx.5UF;"))
                check(PushOriginScan.matchesOwner(spelling)) { spelling }
            for (spelling in listOf("[LX/5uf;", "[LX/5uF;",
                    "LX/5ufExtra;", "LY/5uf;", "5uf", "LX/5uf", "X/5uf;"))
                check(!PushOriginScan.matchesOwner(spelling)) { spelling }
            for ((file, expected, normalized, caseOnly) in listOf(
                    listOf("origin-owner-exact.dex", "LX/5uf;", "0", "0"),
                    listOf("origin-owner-normalized.dex", "LX.5uf;", "1", "0"),
                    listOf("origin-owner-case.dex", "LX/5Uf;", "0", "1"),
                    listOf("origin-owner-package-case.dex", "Lx/5UF;", "0", "1"),
                    listOf("origin-owner-normalized-case.dex", "Lx.5UF;", "1", "1"))) {
                val ownerScan = CallerXrefScan(leaseStringTargets, legacyProbes = true)
                val bytes = File(File(args[0]).parentFile, file).readBytes()
                val meta = DexSourceMetadata()
                val parsed = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                    LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), ownerScan, meta)
                check(!parsed.second && meta.skippedEntries == 0L)
                val upstream = ownerScan.pushUpstream.report(false, true)
                check(upstream.contains("owner=LX/7UA; observed=1"))
                check(upstream.contains("push_upstream_caller caller="))
                val report = ownerScan.pushOrigin.report(false, true)
                check(report.contains("normalized_type_refs=$normalized case_only_type_refs=$caseOnly")) { report }
                check(report.contains("observed=1 fields=1 constructors=1 methods=1"))
                check(report.contains("type_refs=1 normalized_type_refs=$normalized"))
                check(report.contains("method_refs=2 class_defs=1 case_sensitive=0"))
                check(report.contains("requested_descriptor=LX/5uf; resolved_descriptor=$expected candidates=1"))
                check(report.contains("push_origin_field $expected.A00:"))
                check(report.contains("push_origin_signature $expected.<init>()V"))
                check(report.contains("push_origin_signature $expected.A07("))
                check(report.contains("push_origin_invoke caller=$expected.A07("))
                check(report.contains("push_origin_caller caller=LX/OriginCaller;.create()V"))
                check(report.contains("category=notification"))
                check(report.contains("category=credential"))
                for (bad in listOf("PRIVATE", "wrongPackage", "wrongSuffix")) check(!report.contains(bad))
            }
            // Multiple matching descriptors are reported separately and keep their
            // own fields/methods/caller targets, independent of discovery order.
            val variants = CallerXrefScan(leaseStringTargets)
            for (file in listOf("origin-owner-case.dex", "origin-owner-exact.dex")) {
                val meta = DexSourceMetadata()
                val result = parseDexBytes(File(File(args[0]).parentFile, file).readBytes(),
                    LinkedHashMap(), System.currentTimeMillis() + 5000, LinkedHashSet(), LongArray(3),
                    ArrayList(), LinkedHashMap(), variants, meta)
                check(!result.second && meta.skippedEntries == 0L)
            }
            val variantsReport = variants.pushOrigin.report(false, true)
            check(variantsReport.contains("resolved_descriptor=LX/5Uf;,LX/5uf; candidates=2"))
            check(variantsReport.contains("fields=2 constructors=2 methods=2"))
            check(variantsReport.contains("type_refs=2 normalized_type_refs=0 case_only_type_refs=1 method_refs=4 class_defs=2"))
            for (owner in listOf("LX/5Uf;", "LX/5uf;")) {
                check(variantsReport.contains("push_origin_field $owner.A00:"))
                check(variantsReport.contains("push_origin_signature $owner.<init>()V"))
                check(variantsReport.contains("target=$owner.<init>()V"))
            }
            println("PASS 1.9.10 case-insensitive origin resolution, actual descriptors, case/separator counts, distinct identities and real upstream caller edge")
        }

        run {
            val originScan = CallerXrefScan(leaseStringTargets)
            val originXrefs = ArrayList<XrefCandidate>()
            val originOwner = "LX/5uF;" // Actual type spelling differs from the requested owner.
            for ((index, file) in listOf("push-origin-callers.dex", "push-origin.dex").withIndex()) {
                val bytes = File(File(args[0]).parentFile, file).readBytes()
                val meta = DexSourceMetadata()
                val result = parseDexBytes(bytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                    LinkedHashSet(), LongArray(3), originXrefs, LinkedHashMap(), originScan, meta)
                check(!result.second && meta.skippedEntries == 0L)
                if (index == 0) {
                    val partial = originScan.pushOrigin.report(false, false)
                    check(partial.contains("owner=${PushOriginScan.owner} observed=0"))
                    check(partial.contains("resolved_descriptor=$originOwner candidates=1"))
                    check(partial.contains("push_origin_caller caller=LX/PushCaller;"))
                    check(partial.contains("type_refs=1 normalized_type_refs=0 case_only_type_refs=1 method_refs=7 class_defs=0"))
                }
            }
            check(originXrefs.isEmpty())
            val originReport = originScan.pushOrigin.report(false, true)
            check(originReport.startsWith("method_dump push_origin_v1 found="))
            check(originReport.contains("read_only=1 values=0 content=0 guest_invocation=0"))
            check(originReport.contains("scan_complete=1 deadline_hit=0"))
            check(originReport.contains("owner=${PushOriginScan.owner} observed=1 fields=3 constructors=2 methods=5"))
            check(originReport.contains("resolved_descriptor=$originOwner candidates=1"))
            // Resolve per DEX even when the defining DEX precedes reverse callers.
            val reverseScan = CallerXrefScan(leaseStringTargets)
            for (file in listOf("push-origin.dex", "push-origin-callers.dex")) {
                val meta = DexSourceMetadata()
                val result = parseDexBytes(File(File(args[0]).parentFile, file).readBytes(),
                    LinkedHashMap(), System.currentTimeMillis() + 5000, LinkedHashSet(), LongArray(3),
                    ArrayList(), LinkedHashMap(), reverseScan, meta)
                check(!result.second && meta.skippedEntries == 0L)
            }
            check(reverseScan.pushOrigin.report(false, true) == originReport)
            for ((field, type, access, static) in listOf(listOf("A00", "Ljava/lang/Object;", "9", "1"),
                    listOf("A01", "I", "1", "0"), listOf("A02", "[Ljava/lang/String;", "1", "0")))
                check(originReport.contains("push_origin_field $originOwner.$field:$type access=$access static=$static"))
            for (signature in listOf("<init>()V", "<init>(Ljava/lang/String;)V", "<clinit>()V",
                    "handle(Ljava/lang/String;)V", "handle(Ljava/lang/String;)Ljava/lang/Object;", "abstractCall()V", "payloadOnly()V"))
                check(originReport.contains("push_origin_signature $originOwner.$signature ")) { signature }
            check(originReport.contains("abstractCall()V access=1025 code=0 kind=method"))
            for (target in listOf("Lkotlin/Helper;.late()Ljava/lang/Object;", "dynamic_call_site:0", "dynamic_call_site:1"))
                check(originReport.lines().any { it.startsWith("push_origin_invoke ") && it.endsWith("target=$target") })
            check(originScan.pushOrigin.invokes == 329L)
            check(originScan.pushOrigin.strings == 329L)
            check(originScan.pushOrigin.callSites == 669L)
            check(originReport.lines().count { it.startsWith("push_origin_caller ") } == 7)
            check(originReport.contains("push_origin_caller caller=Landroidx/PushBridge;"))
            val originCategories = setOf("empty", "credential", "uri", "address", "notification", "push", "message", "conversation", "other")
            check(originReport.lines().filter { it.startsWith("push_origin_string ") }
                .map { it.substringAfter(" category=") }.toSet() == originCategories)
            check(PushOriginScan.stringCategory("message".repeat(1000)) == "other")
            for (bad in listOf("PRIVATE", "private.example", "token=", "hatch://", "Lookalike",
                    "wrongOwner", "wrongOpcode", "typeOnly", "Ltop/niunaijun/")) check(!originReport.contains(bad)) { bad }
            check(originReport.lines().none { (it.startsWith("push_origin_invoke ") || it.startsWith("push_origin_string ")) && "payloadOnly" in it })
            check(Regex("probe_lane invoke retained=256 lines_omitted=[1-9]").containsMatchIn(originReport))
            check(Regex("probe_lane string retained=256 lines_omitted=[1-9]").containsMatchIn(originReport))
            val damagedOrigin = CallerXrefScan(leaseStringTargets)
            val damagedOriginMeta = DexSourceMetadata()
            val damagedOriginBytes = File(File(args[0]).parentFile, "push-origin-malformed.dex").readBytes()
            val damagedOriginResult = parseDexBytes(damagedOriginBytes, LinkedHashMap(), System.currentTimeMillis() + 5000,
                LinkedHashSet(), LongArray(3), ArrayList(), LinkedHashMap(), damagedOrigin, damagedOriginMeta)
            check(!damagedOriginResult.second && damagedOriginMeta.skippedEntries > 0L)
            check(damagedOrigin.pushOrigin.report(false, false).contains("handle(Ljava/lang/String;)Ljava/lang/Object;"))
            check(damagedOrigin.pushOrigin.strings == 0L)
            val expiredOrigin = CallerXrefScan(leaseStringTargets)
            check(parseDexBytes(damagedOriginBytes, LinkedHashMap(), 0L, LinkedHashSet(), LongArray(3),
                ArrayList(), LinkedHashMap(), expiredOrigin, DexSourceMetadata()).second)
            val emptyOrigin = expiredOrigin.pushOrigin.report(true, false)
            check(emptyOrigin.contains("found=0") && emptyOrigin.contains("scan_complete=0 deadline_hit=1"))
            check(emptyOrigin.contains("owner=${PushOriginScan.owner} observed=0"))
            check(emptyOrigin.contains("resolved_descriptor=none candidates=0"))
            val saturatedOrigin = PushOriginScan()
            for (pkg in listOf("X", "x")) for (u in listOf("u", "U")) for (f in listOf("f", "F"))
                for (sep in listOf("/", ".")) check(saturatedOrigin.typeReference("L${pkg}${sep}5$u$f;"))
            check(!saturatedOrigin.typeReference("[LX/5uf;"))
            for (i in 0..300) {
                val name = "A" + "a".repeat(100) + i
                saturatedOrigin.rows.add("field", "push_origin_field $originOwner.$name:I access=1 static=0")
                saturatedOrigin.method("$originOwner.<init>(L$name;)V", "<init>", 1, true)
                saturatedOrigin.method("$originOwner.$name()V", name, 1, true)
                saturatedOrigin.call("$originOwner.handle()V", "LX/$name;.call()V", i, 110)
                saturatedOrigin.caller("LX/$name;.call()V", "$originOwner.handle()V", 1, i, 110)
                saturatedOrigin.constant("$originOwner.handle()V", "PRIVATE_MESSAGE_BODY", i, 26)
            }
            val saturatedOriginReport = saturatedOrigin.report(false, true)
            check(saturatedOriginReport.toByteArray().size <= 11000)
            val fullOriginReport = saturatedOrigin.report(false, true, 56000)
            check(fullOriginReport.toByteArray(Charsets.UTF_8).size in 11001..56000)
            check(fullOriginReport.lines().count { it.startsWith("push_origin_") } >
                saturatedOriginReport.lines().count { it.startsWith("push_origin_") })
            val originReservations = reserve(saturatedOriginReport, 11000) + upstreamReservations
            check(budgetPresenceSection(originReservations + "tail\n".repeat(20000)).startsWith(originReservations))
            println("PASS 1.9.10 case-only origin fields/methods/invokes, both cross-DEX orders, string categories, payloads, malformed recovery, deadlines, privacy and bounded resolution")
        }

        val description = describeXrefClasses(PresenceEntryTests::class.java.classLoader, emptyList(), null, 20000)
        check(description.contains("class X.7Ub super=Object"))
        check(description.contains("field A00:String static=false"))
        check(description.contains("method invoke(String[])String static=false"))
        check(description.contains("class " + leaseClassName + " super=Object"))
        check(description.contains("class " + leaseContextName + " super=Object"))
        check(description.contains("field A01:1D4 static=false"))
        check(description.contains("method A00(1D4,HatchScreen,Map)void static=false"))
        check(description.contains("method A01(String[])String static=false"))
        check(description.indexOf(leaseClassName) < description.indexOf("X.7Ub"))
        check(description.contains("ctor () access="))
        check(description.toByteArray(Charsets.UTF_8).size <= 20000)
        val missing = describeGatewayMethods(emptyMap(), true)
        check(missing.contains("method_dump presence_entry_v1 targets=2 found=0 deadline_hit=1"))
        check(missing.startsWith("method_dump lease_entry_v1 targets=1 found=0 deadline_hit=1"))
        println("PASS historical fixture: actual Kotlin notification caller/model/lease/entry dumps, full descriptors, operand keys, private categories, late calls, caps and no initialization")
    }
'''
    test = work / 'PresenceEntryTests.kt'
    budget = re.search(r'PRESENCE_CANDIDATE_MAX_BYTES = (\d+)', (Path(__file__).resolve().parents[1] / 'Bcore/src/main/java/top/niunaijun/blackbox/core/system/notification/NotificationChecks.java').read_text())[1]
    test.write_text('import java.io.File\nobject NotificationChecks { const val PRESENCE_CANDIDATE_MAX_BYTES = ' + budget + ' }\nclass PresenceEntryTests {\n' + helpers + fixture + '\n}')
    guest = work / 'GuestMetadata.kt'
    guest.write_text('''package X
class `7Ub` {
    @JvmField var A00: String? = null
    fun invoke(input: Array<String>): String = error("guest invocation")
    companion object { init { error("guest initialization") } }
}
class HatchScreen
class `1D4` {
    @JvmField var A00: String? = null
    fun A01(input: Array<String>): String = error("guest invocation")
    companion object { init { error("guest initialization") } }
}
class `5sf` {
    @JvmField var A01: `1D4`? = null
    fun A00(context: `1D4`, screen: HatchScreen, map: Map<Any, Any>): Unit = error("guest invocation")
    companion object { init { error("guest initialization") } }
}
''')
    for part in ('callers', 'hop'):
        (work / ('reference-' + part + '.dex')).write_bytes(push_reference_fixture(part))
    for part in ('callers', 'definitions', 'all'):
        (work / ('attach-' + part + '.dex')).write_bytes(attach_upstream_fixture(part))
    (work / 'attach-flood.dex').write_bytes(attach_generic_callback_flood())
    handler = 'Lcom/facebook/aura/notifications/push/AuraPushHandler;'
    # Referencing the exact target in method_ids is insufficient to select a DEX.
    noise_methods = [(handler, 'Ak5', 'V', ('Lcom/facebook/push/PushInfraMetaData;', 'Ljava/lang/String;', 'Lorg/json/JSONObject;'))]
    noise_methods += [(f'LX/Noise{i};', 'body', 'V', ()) for i in range(1200)]
    (work / 'target-noise.dex').write_bytes(build_dex(noise_methods, [], ['PRIVATE_NOISE'],
        lambda invoke, const, ti: {i: invoke(0) * 40 + [0x1b] for i in range(1, len(noise_methods))},
        defined_owners={owner for owner, *_ in noise_methods[1:]}))

    bad_body = push_reference_fixture('callers')
    # Locate the first code item by its known pre-sget invoke + seven field reads.
    start = bad_body.index(struct.pack('<HHHH', 0x71, 5, 0, 0x60))
    struct.pack_into('<I', bad_body, start - 4, 1)
    struct.pack_into('<H', bad_body, start, 0x1b)
    (work / 'reference-bad-body.dex').write_bytes(bad_body)
    dexes = [work / 'strings.dex', work / 'plain.dex']
    for path, with_strings in zip(dexes, [True, False]):
        path.write_bytes(dex_fixture(with_strings))
    for name, with_strings, strings_only in [('lease-strings.dex', True, False),
                                            ('lease-plain.dex', False, False), ('lease-only.dex', True, True)]:
        path = work / name
        path.write_bytes(lease_dex_fixture(with_strings, strings_only))
        dexes.append(path)
    routing = work / 'routing-presence-v3.dex'
    routing.write_bytes(routing_and_presence_fixture())
    dexes.append(routing)
    probe = work / 'presence-v2.dex'
    probe.write_bytes(presence_v2_fixture())
    dexes.append(probe)
    (work / 'notification-v185.dex').write_bytes(notification_v185_fixture())
    (work / 'notification-dump.dex').write_bytes(notification_dump_fixture())
    (work / 'notif-model.dex').write_bytes(notification_model_fixture())
    (work / 'notif-model-callers.dex').write_bytes(notification_model_fixture(callers_only=True))
    (work / 'notif-callers.dex').write_bytes(notification_caller_fixture())
    (work / 'notif-callers-only.dex').write_bytes(notification_caller_fixture(callers_only=True))
    (work / 'fcm-entry.dex').write_bytes(fcm_entry_fixture())
    (work / 'fcm-parent.dex').write_bytes(fcm_entry_fixture(parents_only=True))
    (work / 'notif-builder.dex').write_bytes(notification_builder_fixture())
    (work / 'notif-builder-callers.dex').write_bytes(notification_builder_fixture(callers_only=True))
    (work / 'notif-flow.dex').write_bytes(notification_flow_fixture())
    (work / 'notif-flow-callers.dex').write_bytes(notification_flow_fixture(callers_only=True))
    (work / 'notif-source.dex').write_bytes(notification_source_fixture())
    (work / 'notif-source-callers.dex').write_bytes(notification_source_fixture(callers_only=True))
    (work / 'push-handler.dex').write_bytes(push_handler_fixture())
    (work / 'push-handler-callers.dex').write_bytes(push_handler_fixture(callers_only=True))
    (work / 'push-handler-malformed.dex').write_bytes(push_handler_fixture(malformed=True))
    for part in ('callers', 'hop', 'roots', 'all'):
        (work / f'chain-{part}.dex').write_bytes(push_chain_fixture(part))
    (work / 'push-origin.dex').write_bytes(push_handler_fixture(handler='LX/5uF;'))
    (work / 'push-origin-callers.dex').write_bytes(push_handler_fixture(callers_only=True, handler='LX/5uF;'))
    (work / 'push-origin-malformed.dex').write_bytes(push_handler_fixture(malformed=True, handler='LX/5uF;'))
    for name, owner in [('exact', 'LX/5uf;'), ('normalized', 'LX.5uf;'), ('case', 'LX/5Uf;'),
                        ('package-case', 'Lx/5UF;'), ('normalized-case', 'Lx.5UF;')]:
        upstream = 'LX/7UA;'
        methods = [(owner, '<init>', 'V', ()),
                   (owner, 'A07', 'V', ('LX/3FT;', 'LX/3du;', 'LX/3DS;', 'Ljava/lang/String;',
                                       'Lkotlin/jvm/functions/Function1;', 'I', 'I')),
                   (upstream, '<init>', 'V', ('Ljava/lang/Object;', 'Ljava/lang/String;',
                                            'Ljava/lang/String;', 'Ljava/lang/Object;',
                                            'Ljava/lang/Object;', 'LX/2XS;', 'I')),
                   ('LX/OriginCaller;', 'create', 'V', ()),
                   ('LY/5uF;', 'wrongPackage', 'V', ()),
                   ('LX/5ufExtra;', 'wrongSuffix', 'V', ())]
        (work / f'origin-owner-{name}.dex').write_bytes(build_dex(
            methods, [(owner, 'A00', 'Ljava/lang/Object;')],
            ['notification_PRIVATE_BODY', 'token=PRIVATE'],
            lambda invoke, const, ti: {1: const('notification_PRIVATE_BODY') + const('token=PRIVATE') + invoke(2, 0x76),
                                      3: invoke(0, 0x70) + invoke(4) + invoke(5)},
            {owner: ([], [0])}))
    (work / 'push-upstream.dex').write_bytes(push_handler_fixture(handler='LX/7UA;'))
    (work / 'push-upstream-callers.dex').write_bytes(push_handler_fixture(callers_only=True, handler='LX/7UA;'))
    (work / 'push-upstream-malformed.dex').write_bytes(push_handler_fixture(malformed=True, handler='LX/7UA;'))
    return [test, guest], dexes
