#!/usr/bin/env python3
"""Hand-author a tiny but valid TFLite model: CONV_2D(1x1, 3->1 'whiteness') + LOGISTIC.
Input [1,H,W,3] float32 (expects (pixel-127.5)/127.5 normalisation), output [1,H,W,1] sigmoid
(high = bright/white marking). Deterministic demo detector — not trained. Validated with LiteRT."""
import struct, sys
import numpy as np
import flatbuffers

H, W = 256, 512
OUT = "/home/joai/Desktop/LANYX/app/src/main/assets/lane_seg.tflite"

# Enum constants (TFLite schema)
CONV_2D, LOGISTIC = 3, 14
FLOAT32 = 0
CONV2D_OPTIONS = 1           # BuiltinOptions union index
PAD_SAME = 0
ACT_NONE = 0

b = flatbuffers.Builder(4096)

def end_vector(n):
    try:
        return b.EndVector(n)      # older flatbuffers
    except TypeError:
        return b.EndVector()       # newer flatbuffers

def int_vec(values):
    b.StartVector(4, len(values), 4)
    for v in reversed(values):
        b.PrependInt32(v)
    return end_vector(len(values))

def offset_vec(offs):
    b.StartVector(4, len(offs), 4)
    for o in reversed(offs):
        b.PrependUOffsetTRelative(o)
    return end_vector(len(offs))

def byte_vec(data: bytes):
    b.StartVector(1, len(data), 1)
    for x in reversed(data):
        b.PrependByte(x)
    return end_vector(len(data))

# ---- Buffers ----
# buffer 0: empty (convention)
b.StartObject(1); buf0 = b.EndObject()
# buffer 1: conv weights [out=1,kh=1,kw=1,in=3] = 2.0 each
wdata = struct.pack('<3f', 2.0, 2.0, 2.0)
wvec = byte_vec(wdata)
b.StartObject(1); b.PrependUOffsetTRelativeSlot(0, wvec, 0); buf1 = b.EndObject()
# buffer 2: bias [-3.0]
bdata = struct.pack('<f', -3.0)
bvec = byte_vec(bdata)
b.StartObject(1); b.PrependUOffsetTRelativeSlot(0, bvec, 0); buf2 = b.EndObject()
buffers = offset_vec([buf0, buf1, buf2])

# ---- Operator codes ----
def opcode(code):
    b.StartObject(4)
    b.PrependInt8Slot(0, code, 0)    # deprecated_builtin_code
    b.PrependInt32Slot(2, 1, 0)      # version
    b.PrependInt32Slot(3, code, 0)   # builtin_code
    return b.EndObject()
oc_conv = opcode(CONV_2D)
oc_log = opcode(LOGISTIC)
opcodes = offset_vec([oc_conv, oc_log])

# ---- Tensors ----
def tensor(shape, buffer_idx, name):
    shp = int_vec(shape)
    nm = b.CreateString(name)
    b.StartObject(4)
    b.PrependUOffsetTRelativeSlot(0, shp, 0)     # shape
    b.PrependInt8Slot(1, FLOAT32, 0)             # type
    b.PrependUint32Slot(2, buffer_idx, 0)        # buffer
    b.PrependUOffsetTRelativeSlot(3, nm, 0)      # name
    return b.EndObject()
t_in   = tensor([1, H, W, 3], 0, "input")
t_w    = tensor([1, 1, 1, 3], 1, "weights")
t_b    = tensor([1], 2, "bias")
t_conv = tensor([1, H, W, 1], 0, "conv")
t_out  = tensor([1, H, W, 1], 0, "output")
tensors = offset_vec([t_in, t_w, t_b, t_conv, t_out])

# ---- Conv2DOptions ----
b.StartObject(6)
b.PrependInt8Slot(0, PAD_SAME, 0)   # padding
b.PrependInt32Slot(1, 1, 0)         # stride_w
b.PrependInt32Slot(2, 1, 0)         # stride_h
b.PrependInt8Slot(3, ACT_NONE, 0)   # fused_activation
b.PrependInt32Slot(4, 1, 1)         # dilation_w
b.PrependInt32Slot(5, 1, 1)         # dilation_h
conv_opts = b.EndObject()

# ---- Operators ----
# conv: inputs [0,1,2] outputs [3]
ci = int_vec([0, 1, 2]); co = int_vec([3])
b.StartObject(9)
b.PrependUint32Slot(0, 0, 0)                       # opcode_index
b.PrependUOffsetTRelativeSlot(1, ci, 0)            # inputs
b.PrependUOffsetTRelativeSlot(2, co, 0)            # outputs
b.PrependInt8Slot(3, CONV2D_OPTIONS, 0)            # builtin_options_type
b.PrependUOffsetTRelativeSlot(4, conv_opts, 0)     # builtin_options
op_conv = b.EndObject()
# logistic: inputs [3] outputs [4]
li = int_vec([3]); lo = int_vec([4])
b.StartObject(9)
b.PrependUint32Slot(0, 1, 0)
b.PrependUOffsetTRelativeSlot(1, li, 0)
b.PrependUOffsetTRelativeSlot(2, lo, 0)
op_log = b.EndObject()
operators = offset_vec([op_conv, op_log])

# ---- SubGraph ----
sg_in = int_vec([0]); sg_out = int_vec([4])
sg_name = b.CreateString("main")
b.StartObject(5)
b.PrependUOffsetTRelativeSlot(0, tensors, 0)
b.PrependUOffsetTRelativeSlot(1, sg_in, 0)
b.PrependUOffsetTRelativeSlot(2, sg_out, 0)
b.PrependUOffsetTRelativeSlot(3, operators, 0)
b.PrependUOffsetTRelativeSlot(4, sg_name, 0)
subgraph = b.EndObject()
subgraphs = offset_vec([subgraph])

desc = b.CreateString("LANYX whiteness demo")

# ---- Model ----
b.StartObject(8)
b.PrependInt32Slot(0, 3, 0)                        # version
b.PrependUOffsetTRelativeSlot(1, opcodes, 0)       # operator_codes
b.PrependUOffsetTRelativeSlot(2, subgraphs, 0)     # subgraphs
b.PrependUOffsetTRelativeSlot(3, desc, 0)          # description
b.PrependUOffsetTRelativeSlot(4, buffers, 0)       # buffers
model = b.EndObject()

b.Finish(model, file_identifier=b"TFL3")
buf = b.Output()
with open(OUT, "wb") as f:
    f.write(buf)
print("wrote", OUT, len(buf), "bytes")
