' RMusic para Roku: mide las franjas negras que algunos videoclips traen dentro del propio video
' (cine 2.39:1 dentro de 16:9, 4:3 con barras laterales...). Roku no deja leer los cuadros del
' video, así que se usan los "storyboards" de YouTube: hojas JPEG con miniaturas reales del clip.
'
' Decodificador JPEG baseline mínimo: decodifica los coeficientes (Huffman) pero no reconstruye la
' imagen; del bloque 8x8 solo usa la primera columna y la primera fila de coeficientes, que dan
' exactamente el brillo medio de cada fila y de cada columna del bloque. Con eso basta para saber
' qué filas y columnas de cada miniatura son negras.

function Lb_ZigzagCol() as Object
    ' Índice zigzag de los coeficientes F(v, 0) (columna 0) y F(0, u) (fila 0), v/u = 0..7.
    return { col: [0, 2, 3, 9, 10, 20, 21, 35], row: [0, 1, 5, 6, 14, 15, 27, 28] }
end function

function Lb_Weights() as Object
    ' w[p][f] = C(f) * cos((2p+1) f pi / 16) / (4 * sqrt 2), con C(0) = 1/sqrt 2.
    out = []
    pi = 3.14159265358979
    for p = 0 to 7
        row = []
        for f = 0 to 7
            c = 1.0
            if f = 0 then c = 0.7071067811865476
            row.Push(c * Cos((2 * p + 1) * f * pi / 16.0) / 5.656854249492381)
        end for
        out.Push(row)
    end for
    return out
end function

' Tabla de Huffman (JPEG F.15): { maxcode[1..16], valptr, mincode, vals }.
function Lb_Huffman(bytes as Object, p as Integer) as Object
    counts = []
    total = 0
    for i = 1 to 16
        counts.Push(bytes[p + i - 1])
        total = total + bytes[p + i - 1]
    end for
    vals = []
    for i = 0 to total - 1
        vals.Push(bytes[p + 16 + i])
    end for
    maxcode = CreateObject("roArray", 18, false)
    valptr = CreateObject("roArray", 18, false)
    mincode = CreateObject("roArray", 18, false)
    code = 0
    k = 0
    for l = 1 to 16
        n = counts[l - 1]
        if n > 0 then
            valptr[l] = k
            mincode[l] = code
            code = code + n
            k = k + n
            maxcode[l] = code - 1
        else
            maxcode[l] = -1
            valptr[l] = 0
            mincode[l] = 0
        end if
        code = code * 2
    end for
    maxcode[17] = &h7FFFFFFF
    return { maxcode: maxcode, valptr: valptr, mincode: mincode, vals: vals, size: 17 + total }
end function

' Brillo medio de cada fila (rows) y columna (cols) de la imagen, o invalid si no es baseline.
function Lb_Profile(bytes as Object) as Dynamic
    n = bytes.Count()
    if n < 4 or bytes[0] <> &hFF or bytes[1] <> &hD8 then return invalid
    qt = [invalid, invalid, invalid, invalid]
    dc = [invalid, invalid, invalid, invalid]
    ac = [invalid, invalid, invalid, invalid]
    comps = []
    width = 0
    height = 0
    restart = 0
    scanStart = -1
    scanComps = []
    cursor = 2
    while cursor + 4 <= n
        if bytes[cursor] <> &hFF then return invalid
        marker = bytes[cursor + 1]
        cursor = cursor + 2
        if marker = &hD8 or marker = &h01 or (marker >= &hD0 and marker <= &hD7) then
            ' sin longitud
        else if marker = &hD9 then
            exit while
        else
            length = bytes[cursor] * 256 + bytes[cursor + 1]
            seg = cursor + 2
            segEnd = cursor + length
            if marker = &hDB then
                p = seg
                while p < segEnd
                    precision = Int(bytes[p] / 16)
                    id = bytes[p] and 15
                    p = p + 1
                    table = []
                    for i = 0 to 63
                        if precision = 0 then
                            table.Push(bytes[p])
                            p = p + 1
                        else
                            table.Push(bytes[p] * 256 + bytes[p + 1])
                            p = p + 2
                        end if
                    end for
                    qt[id] = table
                end while
            else if marker = &hC0 or marker = &hC1 then
                height = bytes[seg + 1] * 256 + bytes[seg + 2]
                width = bytes[seg + 3] * 256 + bytes[seg + 4]
                count = bytes[seg + 5]
                for i = 0 to count - 1
                    b = seg + 6 + i * 3
                    comps.Push({ id: bytes[b], h: Int(bytes[b + 1] / 16), v: bytes[b + 1] and 15, tq: bytes[b + 2], pred: 0 })
                end for
            else if marker = &hC2 or marker = &hC3 or (marker >= &hC5 and marker <= &hCF and marker <> &hC8 and marker <> &hCC) then
                return invalid
            else if marker = &hC4 then
                p = seg
                while p < segEnd
                    tc = Int(bytes[p] / 16)
                    th = bytes[p] and 15
                    t = Lb_Huffman(bytes, p + 1)
                    if tc = 0 then
                        dc[th] = t
                    else
                        ac[th] = t
                    end if
                    p = p + t.size
                end while
            else if marker = &hDD then
                restart = bytes[seg] * 256 + bytes[seg + 1]
            else if marker = &hDA then
                ns = bytes[seg]
                for i = 0 to ns - 1
                    cid = bytes[seg + 1 + i * 2]
                    tables = bytes[seg + 2 + i * 2]
                    for each c in comps
                        if c.id = cid then
                            c.td = Int(tables / 16)
                            c.ta = tables and 15
                            scanComps.Push(c)
                        end if
                    end for
                end for
                scanStart = segEnd
                exit while
            end if
            cursor = segEnd
        end if
    end while
    if scanStart < 0 or width = 0 or comps.Count() = 0 then return invalid
    hmax = 1
    vmax = 1
    for each c in comps
        if c.h > hmax then hmax = c.h
        if c.v > vmax then vmax = c.v
    end for
    mcusX = Int((width + 8 * hmax - 1) / (8 * hmax))
    mcusY = Int((height + 8 * vmax - 1) / (8 * vmax))
    rows = CreateObject("roArray", height, false)
    cols = CreateObject("roArray", width, false)
    for i = 0 to height - 1
        rows[i] = 0.0
    end for
    for i = 0 to width - 1
        cols[i] = 0.0
    end for
    w = Lb_Weights()
    zz = Lb_ZigzagCol()
    kCol = CreateObject("roArray", 64, false)
    kRow = CreateObject("roArray", 64, false)
    for i = 0 to 63
        kCol[i] = -1
        kRow[i] = -1
    end for
    for i = 0 to 7
        kCol[zz.col[i]] = i
        kRow[zz.row[i]] = i
    end for
    luma = comps[0]
    ' Lector de bits (en variables locales: mucho más rápido que en un objeto).
    p = scanStart
    bitBuf = 0
    bitCnt = 0
    fcol = [0, 0, 0, 0, 0, 0, 0, 0]
    frow = [0, 0, 0, 0, 0, 0, 0, 0]
    mcu = 0
    total = mcusX * mcusY
    while mcu < total
        if restart > 0 and mcu > 0 and (mcu mod restart) = 0 then
            ' Marcador RSTn: se alinea al byte y se reinician las predicciones DC.
            bitCnt = 0
            bitBuf = 0
            while p + 1 < n and not (bytes[p] = &hFF and bytes[p + 1] >= &hD0 and bytes[p + 1] <= &hD7)
                p = p + 1
            end while
            p = p + 2
            for each c in comps
                c.pred = 0
            end for
        end if
        mx = mcu mod mcusX
        my = Int(mcu / mcusX)
        for each c in scanComps
            q = qt[c.tq]
            dct = dc[c.td]
            act = ac[c.ta]
            isLuma = c.id = luma.id
            for bv = 0 to c.v - 1
                for bh = 0 to c.h - 1
                    ' ---- DC
                    for i = 0 to 7
                        fcol[i] = 0
                        frow[i] = 0
                    end for
                    table = dct
                    code = 0
                    l = 0
                    while true
                        if bitCnt = 0 then
                            if p >= n then return invalid
                            byte = bytes[p]
                            if byte = &hFF then
                                nextByte = bytes[p + 1]
                                if nextByte = 0 then
                                    p = p + 2
                                else
                                    byte = 0
                                end if
                            else
                                p = p + 1
                            end if
                            bitBuf = byte
                            bitCnt = 8
                        end if
                        bitCnt = bitCnt - 1
                        code = code * 2 + ((bitBuf >> bitCnt) and 1)
                        l = l + 1
                        if l > 16 then return invalid
                        if code <= table.maxcode[l] then exit while
                    end while
                    s = table.vals[table.valptr[l] + code - table.mincode[l]]
                    diff = 0
                    if s > 0 then
                        v = 0
                        for i = 1 to s
                            if bitCnt = 0 then
                                if p >= n then return invalid
                                byte = bytes[p]
                                if byte = &hFF then
                                    if bytes[p + 1] = 0 then
                                        p = p + 2
                                    else
                                        byte = 0
                                    end if
                                else
                                    p = p + 1
                                end if
                                bitBuf = byte
                                bitCnt = 8
                            end if
                            bitCnt = bitCnt - 1
                            v = v * 2 + ((bitBuf >> bitCnt) and 1)
                        end for
                        if v < (1 << (s - 1)) then v = v - (1 << s) + 1
                        diff = v
                    end if
                    c.pred = c.pred + diff
                    if isLuma then
                        fcol[0] = c.pred * q[0]
                        frow[0] = fcol[0]
                    end if
                    ' ---- AC
                    table = act
                    k = 1
                    while k < 64
                        code = 0
                        l = 0
                        while true
                            if bitCnt = 0 then
                                if p >= n then return invalid
                                byte = bytes[p]
                                if byte = &hFF then
                                    if bytes[p + 1] = 0 then
                                        p = p + 2
                                    else
                                        byte = 0
                                    end if
                                else
                                    p = p + 1
                                end if
                                bitBuf = byte
                                bitCnt = 8
                            end if
                            bitCnt = bitCnt - 1
                            code = code * 2 + ((bitBuf >> bitCnt) and 1)
                            l = l + 1
                            if l > 16 then return invalid
                            if code <= table.maxcode[l] then exit while
                        end while
                        rs = table.vals[table.valptr[l] + code - table.mincode[l]]
                        r = Int(rs / 16)
                        s = rs and 15
                        if s = 0 then
                            if r = 15 then
                                k = k + 16
                            else
                                exit while
                            end if
                        else
                            k = k + r
                            v = 0
                            for i = 1 to s
                                if bitCnt = 0 then
                                    if p >= n then return invalid
                                    byte = bytes[p]
                                    if byte = &hFF then
                                        if bytes[p + 1] = 0 then
                                            p = p + 2
                                        else
                                            byte = 0
                                        end if
                                    else
                                        p = p + 1
                                    end if
                                    bitBuf = byte
                                    bitCnt = 8
                                end if
                                bitCnt = bitCnt - 1
                                v = v * 2 + ((bitBuf >> bitCnt) and 1)
                            end for
                            if v < (1 << (s - 1)) then v = v - (1 << s) + 1
                            if isLuma and k < 64 then
                                if kCol[k] >= 0 then fcol[kCol[k]] = v * q[k]
                                if kRow[k] >= 0 then frow[kRow[k]] = v * q[k]
                            end if
                            k = k + 1
                        end if
                    end while
                    if isLuma then
                        bx = (mx * c.h + bh) * 8
                        by = (my * c.v + bv) * 8
                        for y = 0 to 7
                            if by + y < height then
                                wy = w[y]
                                rows[by + y] = rows[by + y] + 128 + wy[0] * fcol[0] + wy[1] * fcol[1] + wy[2] * fcol[2] + wy[3] * fcol[3] + wy[4] * fcol[4] + wy[5] * fcol[5] + wy[6] * fcol[6] + wy[7] * fcol[7]
                            end if
                        end for
                        for x = 0 to 7
                            if bx + x < width then
                                wx = w[x]
                                cols[bx + x] = cols[bx + x] + 128 + wx[0] * frow[0] + wx[1] * frow[1] + wx[2] * frow[2] + wx[3] * frow[3] + wx[4] * frow[4] + wx[5] * frow[5] + wx[6] * frow[6] + wx[7] * frow[7]
                            end if
                        end for
                    end if
                end for
            end for
        end for
        mcu = mcu + 1
    end while
    blocksPerRow = Int((width + 7) / 8)
    blocksPerCol = Int((height + 7) / 8)
    for i = 0 to height - 1
        rows[i] = rows[i] / blocksPerRow
    end for
    for i = 0 to width - 1
        cols[i] = cols[i] / blocksPerCol
    end for
    return { width: width, height: height, rows: rows, cols: cols }
end function

' Franjas de una hoja de miniaturas (tileW x tileH, en cuadrícula): para cada fila y columna de la
' miniatura, el brillo más alto entre las filas/columnas de miniaturas; si sigue negro, es franja.
' { top, bottom, left, right } en fracción de la miniatura, o invalid.
function Lb_Bars(profile as Object, tileW as Integer, tileH as Integer) as Dynamic
    if profile = invalid or tileW <= 0 or tileH <= 0 then return invalid
    gridRows = Int(profile.height / tileH)
    gridCols = Int(profile.width / tileW)
    if gridRows < 1 or gridCols < 1 then return invalid
    rowMax = []
    for y = 0 to tileH - 1
        best = 0
        for t = 0 to gridRows - 1
            value = profile.rows[t * tileH + y]
            if value > best then best = value
        end for
        rowMax.Push(best)
    end for
    colMax = []
    for x = 0 to tileW - 1
        best = 0
        for t = 0 to gridCols - 1
            value = profile.cols[t * tileW + x]
            if value > best then best = value
        end for
        colMax.Push(best)
    end for
    return {
        top: Lb_Edge(rowMax, true) / tileH, bottom: Lb_Edge(rowMax, false) / tileH
        left: Lb_Edge(colMax, true) / tileW, right: Lb_Edge(colMax, false) / tileW
    }
end function

' Filas (o columnas) negras seguidas desde un borde; menos de 2 no cuenta (bordes de compresión).
function Lb_Edge(values as Object, fromStart as Boolean) as Integer
    count = 0
    limit = Int(values.Count() / 3)
    while count < limit
        if fromStart then
            v = values[count]
        else
            v = values[values.Count() - 1 - count]
        end if
        if v >= 30 then exit while
        count = count + 1
    end while
    if count < 2 then return 0
    return count
end function

' Franjas horizontales (cine) del videoclip videoId, en fracción de la altura del cuadro:
' { top, bottom } o invalid. Se usan las tres capturas automáticas de YouTube (25 %, 50 % y 75 % del
' video, JPEG de 320x180). Solo cuenta si las tres muestran franjas simétricas: una escena oscura
' no debe provocar un recorte. Las hojas de storyboard serían mejores, pero llegan en WebP.
function Lb_ForVideo(videoId as String) as Dynamic
    port = CreateObject("roMessagePort")
    bars = invalid
    for each name in ["mq1", "mq2", "mq3"]
        path = "tmp:/rm_frame.jpg"
        xfer = RM_NewTransfer("https://i.ytimg.com/vi/" + videoId + "/" + name + ".jpg", { "User-Agent": RM_BrowserUA(), "Accept": "image/jpeg" }, port)
        if not xfer.AsyncGetToFile(path) then return invalid
        msg = Wait(8000, port)
        if msg = invalid or msg.GetResponseCode() <> 200 then return invalid
        bytes = CreateObject("roByteArray")
        bytes.ReadFile(path)
        profile = Lb_Profile(bytes)
        if profile = invalid then return invalid
        top = Lb_Edge(profile.rows, true)
        bottom = Lb_Edge(profile.rows, false)
        print "RMusic franjas "; videoId; " "; name; ": arriba "; top; " abajo "; bottom; " de "; profile.height
        ' Franjas de cine: iguales arriba y abajo (±4 px). Si no, este cuadro dice "sin franjas".
        frameBars = 0
        if top > 0 and bottom > 0 and Abs(top - bottom) <= 4 then
            frameBars = top
            if bottom < frameBars then frameBars = bottom
        end if
        if bars = invalid or frameBars < bars then bars = frameBars
        if bars = 0 then exit for
    end for
    if bars = invalid or bars = 0 then return { top: 0, bottom: 0 }
    return { top: bars / 180.0, bottom: bars / 180.0 }
end function
