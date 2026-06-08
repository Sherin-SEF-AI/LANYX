package com.lanyx.mapper.geometry

/** Small, allocation-free math helpers used by the lifting path. */
object Vec {

    /**
     * Rotate vector (vx,vy,vz) by the (assumed unit) quaternion (qx,qy,qz,qw) — ARCore stores
     * rotation quaternions in [x,y,z,w] order — writing the result into [out] (size >= 3).
     *
     * Uses the general form v' = (s² − u·u)·v + 2(u·v)·u + 2s·(u×v), which stays correct even if
     * the quaternion is slightly non-normalised.
     */
    fun rotateByQuaternion(
        qx: Float, qy: Float, qz: Float, qw: Float,
        vx: Float, vy: Float, vz: Float,
        out: FloatArray,
    ) {
        val s = qw
        val dot = qx * vx + qy * vy + qz * vz
        val ss = s * s - (qx * qx + qy * qy + qz * qz)
        // cross = u × v
        val cx = qy * vz - qz * vy
        val cy = qz * vx - qx * vz
        val cz = qx * vy - qy * vx
        out[0] = ss * vx + 2f * dot * qx + 2f * s * cx
        out[1] = ss * vy + 2f * dot * qy + 2f * s * cy
        out[2] = ss * vz + 2f * dot * qz + 2f * s * cz
    }
}

/** Median of a list of floats. Returns NaN for an empty list. Does not mutate the input. */
fun medianOf(values: List<Float>): Float {
    if (values.isEmpty()) return Float.NaN
    val sorted = values.sorted()
    val n = sorted.size
    return if (n % 2 == 1) sorted[n / 2]
    else 0.5f * (sorted[n / 2 - 1] + sorted[n / 2])
}
