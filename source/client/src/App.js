import React, { useState } from "react";
import { motion } from "framer-motion";
import {
  CloudUpload,
  Search,
  Download,
  CheckCircle2,
  XCircle,
} from "lucide-react";

function App() {
  const [file, setFile] = useState(null);
  const [message, setMessage] = useState("");
  const [loading, setLoading] = useState(false);
  const [downloading, setDownloading] = useState(false);
  const [finding, setFinding] = useState(false);
  const [infoHash, setInfoHash] = useState("");
  const [foundFile, setFoundFile] = useState(null);

  const defaultApiBase = (() => {
    const host = window.location.hostname === "localhost"
      ? "127.0.0.1"
      : window.location.hostname;
    return `${window.location.protocol}//${host}:8080`;
  })();

  const API_BASE = process.env.REACT_APP_API_URL || defaultApiBase;

  // Upload
  const handleFileChange = (e) => {
    setFile(e.target.files[0]);
    setMessage("");
  };

  const handleUpload = async () => {
    if (!file) return alert("Vui lòng chọn file trước!");

    const formData = new FormData();
    formData.append("file", file);
    setLoading(true);
    setMessage("⏳ Đang tải lên...");

    try {
      const res = await fetch(`${API_BASE}/upload`, { method: "POST", body: formData });
      if (!res.ok) throw new Error("Lỗi máy chủ trong quá trình upload");
      const result = await res.json();
      setMessage(`✅ Upload thành công: ${result.hash}`);
      if (result.hash) setInfoHash(result.hash);
    } catch (err) {
      setMessage("❌ Upload thất bại: " + err.message);
    } finally {
      setLoading(false);
    }
  };

  // Find
  const handleFind = async () => {
    if (!infoHash) return alert("Vui lòng nhập InfoHash!");
    setFinding(true);
    setFoundFile(null);
    setMessage("🔍 Đang tìm file...");

    try {
      const res = await fetch(`${API_BASE}/find?hash=${infoHash}`);
      if (!res.ok) throw new Error("Không tìm thấy file");
      const data = await res.json();
      setFoundFile(data);
      setMessage("✅ Đã tìm thấy file!");
    } catch (err) {
      setMessage("❌ " + err.message);
    } finally {
      setFinding(false);
    }
  };

  // Download
  const handleDownload = async () => {
    if (!foundFile) return alert("Vui lòng tìm file trước!");
    setDownloading(true);
    try {
      const res = await fetch(`${API_BASE}/download/magnet?hash=${infoHash}`);
      if (!res.ok) throw new Error("Tải xuống thất bại");
      const blob = await res.blob();
      const url = window.URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = foundFile.fileName || "download.file";
      a.click();
      window.URL.revokeObjectURL(url);
    } catch (err) {
      setMessage("❌ " + err.message);
    } finally {
      setDownloading(false);
    }
  };

  return (
    <div className="min-h-screen bg-gradient-to-br from-slate-100 via-blue-50 to-indigo-100 flex flex-col items-center justify-center p-6">
      {/* Title */}
      <div className="text-center mb-8">
        <motion.h1
          initial={{ opacity: 0, y: -20 }}
          animate={{ opacity: 1, y: 0 }}
          className="text-4xl font-extrabold text-indigo-700 tracking-tight"
        >
          📤 Hệ thống Chia sẻ File (Nhóm 6)
        </motion.h1>
        <motion.p
          initial={{ opacity: 0, y: 10 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ delay: 0.2 }}
          className="text-lg text-gray-600 mt-2 font-medium"
        >
          Sử dụng <span className="text-indigo-600 font-semibold">DHT & BitTorrent</span> để upload / download file
        </motion.p>
      </div>

      {/* Main Card */}
      <motion.div
        initial={{ opacity: 0, scale: 0.95 }}
        animate={{ opacity: 1, scale: 1 }}
        transition={{ duration: 0.4 }}
        className="bg-white/70 backdrop-blur-xl border border-indigo-100 shadow-2xl rounded-3xl w-full max-w-2xl p-8"
      >
        {/* Upload Section */}
        <motion.div
          whileHover={{ scale: 1.02 }}
          className="border-2 border-dashed border-indigo-300 rounded-2xl p-8 text-center hover:bg-indigo-50/60 cursor-pointer transition"
          onClick={() => document.getElementById("fileInput").click()}
        >
          <CloudUpload className="mx-auto mb-4 text-indigo-500" size={50} />
          <p className="text-gray-600 text-lg">
            {file ? (
              <>
                <span className="font-semibold">{file.name}</span> (
                {(file.size / 1024).toFixed(2)} KB)
              </>
            ) : (
              "Nhấn hoặc kéo file vào đây để chọn"
            )}
          </p>
          <input id="fileInput" type="file" onChange={handleFileChange} className="hidden" />
        </motion.div>

        {/* Upload Button */}
        <motion.button
          onClick={handleUpload}
          disabled={!file || loading}
          whileTap={{ scale: 0.97 }}
          whileHover={{ scale: 1.03 }}
          className={`mt-5 flex items-center justify-center gap-2 w-full py-3 rounded-xl font-semibold shadow-md transition-all
            ${
              loading
                ? "bg-indigo-300 cursor-not-allowed text-white"
                : "bg-gradient-to-r from-indigo-500 to-blue-500 hover:from-indigo-600 hover:to-blue-600 text-white"
            }
          `}
        >
          <CloudUpload size={20} />
          {loading ? "Đang tải lên..." : "Tải lên"}
        </motion.button>

        {/* Find Section */}
        <div className="mt-10">
          <h2 className="text-xl font-semibold text-indigo-700 mb-4 flex items-center gap-2 justify-center">
            <Search size={22} /> Tìm kiếm file
          </h2>

          <div className="flex flex-col sm:flex-row items-center gap-3">
            <input
              type="text"
              placeholder="Nhập mã InfoHash..."
              value={infoHash}
              onChange={(e) => setInfoHash(e.target.value)}
              className="flex-1 w-full pl-4 pr-4 py-3 rounded-xl border border-indigo-200 focus:border-indigo-500 focus:ring-2 focus:ring-indigo-200 outline-none transition duration-200 bg-white/80 backdrop-blur-sm shadow-sm placeholder-gray-400"
            />

            <motion.button
              whileHover={{ scale: 1.05 }}
              whileTap={{ scale: 0.97 }}
              onClick={handleFind}
              disabled={finding || !infoHash}
              className={`rounded-xl px-8 py-3 font-semibold shadow-md transition-all duration-200
                ${
                  finding
                    ? "bg-gray-300 text-gray-600 cursor-not-allowed shadow-inner"
                    : "bg-gradient-to-r from-blue-500 to-indigo-500 text-white hover:from-blue-600 hover:to-indigo-600"
                }
              `}
            >
              {finding ? "⏳ Đang tìm kiếm..." : "Tìm kiếm"}
            </motion.button>
          </div>

          {foundFile && (
            <motion.div
              initial={{ opacity: 0, y: 10 }}
              animate={{ opacity: 1, y: 0 }}
              className="mt-6 bg-indigo-50 border border-indigo-100 p-5 rounded-2xl shadow-sm text-center"
            >
              <p className="font-medium text-gray-700">
                📄 <strong>{foundFile.fileName}</strong>
              </p>
              <p className="text-sm text-gray-500 mt-1">
                Kích thước:{" "}
                {foundFile.size
                  ? (foundFile.size / 1024).toFixed(2) + " KB"
                  : "Không xác định"}
              </p>
            </motion.div>
          )}
        </div>

        {/* Download Button */}
        <motion.button
          whileTap={{ scale: 0.97 }}
          whileHover={{ scale: 1.03 }}
          onClick={handleDownload}
          disabled={!foundFile || downloading}
          className={`mt-8 flex items-center justify-center gap-2 w-full py-3 rounded-xl font-semibold shadow-md transition-all
            ${
              downloading
                ? "bg-green-300 cursor-not-allowed text-white"
                : "bg-gradient-to-r from-green-500 to-emerald-500 hover:from-green-600 hover:to-emerald-600 text-white"
            }
          `}
        >
          <Download size={20} />
          {downloading ? "Đang tải xuống..." : "Tải xuống"}
        </motion.button>

        {/* Message Toast */}
        {message && (
          <motion.div
            initial={{ opacity: 0, y: 20 }}
            animate={{ opacity: 1, y: 0 }}
            className={`mt-6 flex items-center justify-center gap-2 p-4 rounded-xl text-sm font-medium shadow-sm ${
              message.includes("✅")
                ? "bg-green-100 text-green-700"
                : message.includes("❌")
                ? "bg-red-100 text-red-700"
                : "bg-yellow-100 text-yellow-700"
            }`}
          >
            {message.includes("✅") ? (
              <CheckCircle2 size={20} />
            ) : message.includes("❌") ? (
              <XCircle size={20} />
            ) : null}
            <span>{message}</span>
          </motion.div>
        )}
      </motion.div>

      <p className="mt-8 text-gray-400 text-sm">
        Built with 💙 React + TailwindCSS + Framer Motion
      </p>
    </div>
  );
}

export default App;

