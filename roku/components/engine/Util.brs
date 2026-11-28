' RMusic para Roku: utilidades comunes del motor (JSON, texto, tiempo).
' Este archivo se incluye en todos los componentes que usan el motor.

function RM_IsStr(v as Dynamic) as Boolean
    t = Type(v)
    return t = "String" or t = "roString"
end function

function RM_IsAA(v as Dynamic) as Boolean
    return Type(v) = "roAssociativeArray"
end function

function RM_IsArr(v as Dynamic) as Boolean
    return Type(v) = "roArray"
end function

function RM_IsNum(v as Dynamic) as Boolean
    t = Type(v)
    return t = "Integer" or t = "roInt" or t = "roInteger" or t = "LongInteger" or t = "roLongInteger" or t = "Float" or t = "roFloat" or t = "Double" or t = "roDouble" or t = "roIntrinsicDouble"
end function

function RM_IsBool(v as Dynamic) as Boolean
    t = Type(v)
    return t = "Boolean" or t = "roBoolean"
end function

' true solo si v es el booleano true (comparar invalid = true da error en BrightScript).
function RM_True(v as Dynamic) as Boolean
    if RM_IsBool(v) then return v
    return false
end function

' Sigue claves (texto) e índices (números); invalid en cuanto falta un paso.
function RM_At(value as Dynamic, path as Object) as Dynamic
    cur = value
    for each k in path
        if RM_IsAA(cur) and RM_IsStr(k) then
            cur = cur.Lookup(k)
        else if RM_IsArr(cur) and RM_IsNum(k) then
            if k >= 0 and k < cur.Count() then
                cur = cur[k]
            else
                return invalid
            end if
        else
            return invalid
        end if
        if cur = invalid then return invalid
    end for
    return cur
end function

function RM_Str(value as Dynamic, path = [] as Object) as String
    v = RM_At(value, path)
    if RM_IsStr(v) then return v
    if RM_IsNum(v) then return RM_NumStr(v)
    return ""
end function

function RM_Num(value as Dynamic, path = [] as Object) as Dynamic
    v = RM_At(value, path)
    if RM_IsNum(v) then return v
    if RM_IsStr(v) then return RM_Val(v)
    return 0
end function

' Val() devuelve Float (24 bits de precisión): los enteros se leen exactos con base 10.
function RM_Val(text as String) as Dynamic
    t = text.Trim()
    if Len(t) > 0 and (Len(t) < 10 or (Len(t) = 10 and t <= "2147483647")) and CreateObject("roRegex", "^-?[0-9]+$", "").IsMatch(t) then return Val(t, 10)
    return Val(t)
end function

function RM_Arr(value as Dynamic, path = [] as Object) as Object
    v = RM_At(value, path)
    if RM_IsArr(v) then return v
    return []
end function

function RM_Obj(value as Dynamic, path = [] as Object) as Dynamic
    v = RM_At(value, path)
    if RM_IsAA(v) then return v
    return invalid
end function

' Número sin decimales ni espacios ("12", no " 12").
function RM_NumStr(v as Dynamic) as String
    if Type(v) = "Integer" or Type(v) = "roInt" or Type(v) = "roInteger" or Type(v) = "LongInteger" or Type(v) = "roLongInteger" then return v.ToStr()
    if v = Int(v) and Abs(v) < 2000000000 then return Int(v).ToStr()
    return Str(v).Trim()
end function

' Objeto JSON con las claves exactamente como se escriben (para enviar a los servidores).
function RM_J(pairs as Object) as Object
    aa = {}
    aa.SetModeCaseSensitive()
    i = 0
    while i + 1 < pairs.Count()
        aa.AddReplace(pairs[i], pairs[i + 1])
        i = i + 2
    end while
    return aa
end function

' Todos los objetos del árbol que tienen la clave `key`, en profundidad (con límites).
function RM_Collect(value as Dynamic, key as String, out as Object, depth = 0 as Integer) as Object
    if depth > 40 or out.Count() > 500 then return out
    if RM_IsAA(value) then
        found = value.Lookup(key)
        if RM_IsAA(found) then out.Push(found)
        for each name in value
            if LCase(name) <> LCase(key) then RM_Collect(value[name], key, out, depth + 1)
        end for
    else if RM_IsArr(value) then
        for each item in value
            RM_Collect(item, key, out, depth + 1)
        end for
    end if
    return out
end function

function RM_Now() as Integer
    return CreateObject("roDateTime").AsSeconds()
end function

function RM_Escape(text as String) as String
    return CreateObject("roUrlTransfer").Escape(text)
end function

function RM_Unescape(text as String) as String
    return CreateObject("roUrlTransfer").Unescape(text)
end function

function RM_PadLeft(text as String, size as Integer, fill as String) as String
    while Len(text) < size
        text = fill + text
    end while
    return text
end function

' Bits de a XOR b (BrightScript no tiene operador xor).
function RM_Xor(a as Integer, b as Integer) as Integer
    r = 0
    bit = 1
    for i = 0 to 30
        if (a and bit) <> (b and bit) then r = r + bit
        bit = bit * 2
    end for
    return r
end function

' 3:25 / 1:02:07
function RM_Clock(ms as Dynamic) as String
    if not RM_IsNum(ms) or ms < 0 then ms = 0
    total = Int(ms / 1000)
    h = Int(total / 3600)
    mi = Int((total mod 3600) / 60)
    s = total mod 60
    if h > 0 then return h.ToStr() + ":" + RM_PadLeft(mi.ToStr(), 2, "0") + ":" + RM_PadLeft(s.ToStr(), 2, "0")
    return mi.ToStr() + ":" + RM_PadLeft(s.ToStr(), 2, "0")
end function

' Igual que SpotifyWeb.normalize de Android: sin acentos, minúsculas, solo letras y números.
function RM_Normalize(text as Dynamic) as String
    if not RM_IsStr(text) then return ""
    s = LCase(text)
    pairs = [
        ["á", "a"], ["à", "a"], ["ä", "a"], ["â", "a"], ["ã", "a"], ["å", "a"], ["Á", "a"], ["À", "a"], ["Ä", "a"], ["Â", "a"], ["Ã", "a"]
        ["é", "e"], ["è", "e"], ["ë", "e"], ["ê", "e"], ["É", "e"], ["È", "e"], ["Ë", "e"], ["Ê", "e"]
        ["í", "i"], ["ì", "i"], ["ï", "i"], ["î", "i"], ["Í", "i"], ["Ì", "i"], ["Ï", "i"], ["Î", "i"]
        ["ó", "o"], ["ò", "o"], ["ö", "o"], ["ô", "o"], ["õ", "o"], ["ø", "o"], ["Ó", "o"], ["Ò", "o"], ["Ö", "o"], ["Ô", "o"], ["Õ", "o"], ["Ø", "o"]
        ["ú", "u"], ["ù", "u"], ["ü", "u"], ["û", "u"], ["Ú", "u"], ["Ù", "u"], ["Ü", "u"], ["Û", "u"]
        ["ñ", "n"], ["Ñ", "n"], ["ç", "c"], ["Ç", "c"], ["ý", "y"], ["ÿ", "y"], ["ß", "ss"], ["æ", "ae"], ["œ", "oe"]
        ["’", " "], ["‘", " "], ["“", " "], ["”", " "], ["–", " "], ["—", " "], ["¿", " "], ["¡", " "], ["·", " "], ["…", " "], ["«", " "], ["»", " "]
    ]
    for each p in pairs
        if Instr(1, s, p[0]) > 0 then s = s.Replace(p[0], p[1])
    end for
    re = CreateObject("roRegex", "[\s\x21-\x2F\x3A-\x40\x5B-\x60\x7B-\x7E]+", "")
    s = re.ReplaceAll(s, " ")
    return s.Trim()
end function

function RM_Words(text as Dynamic) as Object
    out = []
    for each w in RM_Normalize(text).Split(" ")
        if w <> "" then out.Push(w)
    end for
    return out
end function

' Parte de las palabras de a que también aparecen en b (0..1).
function RM_Overlap(a as Dynamic, b as Dynamic) as Float
    source = RM_Words(a)
    if source.Count() = 0 then return 0.0
    target = {}
    target.SetModeCaseSensitive()
    for each w in RM_Words(b)
        target[w] = true
    end for
    hits = 0
    for each w in source
        if target.DoesExist(w) then hits = hits + 1
    end for
    return hits / source.Count()
end function

function RM_Contains(list as Object, value as Dynamic) as Boolean
    for each v in list
        if v = value then return true
    end for
    return false
end function

' Mensaje de error legible a partir de lo que llegue a un catch.
function RM_ErrorText(e as Dynamic) as String
    if RM_IsAA(e) then
        if RM_IsStr(e.message) and e.message <> "" then return e.message
        return "Error " + RM_Str(e, ["number"])
    end if
    if RM_IsStr(e) then return e
    return "Error desconocido"
end function
