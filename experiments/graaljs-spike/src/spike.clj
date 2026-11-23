(ns spike
  "GraalJS feasibility: load the ProseMirror authority bundle into the JVM,
  check correctness against Node-generated fixtures, and time it."
  (:import (org.graalvm.polyglot Context Engine Source)
           (java.util.concurrent Executors Future)))

(defn fixture [f] (slurp (str "fixtures/" f)))

(defn now-ms [] (/ (System/nanoTime) 1e6))

(def bundle (Source/create "js" (slurp "dist/pm-authority.js")))

(defn context
  "One JS context. A shared Engine lets contexts share parsed code."
  [^Engine engine]
  (let [ctx (-> (Context/newBuilder (into-array String ["js"]))
                (.engine engine)
                (.option "js.ecmascript-version" "2022")
                (.build))]
    (.eval ctx bundle)
    ctx))

(defn authority [^Context ctx]
  (let [a (-> ctx (.getBindings "js") (.getMember "PMAuthority"))
        f (fn [name] (.getMember a name))]
    {:apply-steps  (let [m (f "applySteps")]  (fn [doc steps] (.asString (.execute m (object-array [doc steps 10000000])))))
     :load         (let [m (f "load")]        (fn [id v doc] (.execute m (object-array [id (int v) doc]))))
     :apply-cached (let [m (f "applyCached")] (fn [id v steps] (.asString (.execute m (object-array [id (int v) steps 10000000])))))
     :doc-json     (let [m (f "docJSON")]     (fn [id] (.asString (.execute m (object-array [id])))))}))

(defn bench [label n f]
  (let [t0 (now-ms)
        _ (dotimes [_ n] (f))
        ms (/ (- (now-ms) t0) n)]
    (println (format "%-44s %8.3f ms/op  (n=%d)" label ms n))
    ms))

(defn warm-curve
  "Latency of consecutive batches from a cold context: shows JIT warm-up."
  [label f]
  (let [samples (vec (for [_ (range 400)] (let [t (now-ms)] (f) (- (now-ms) t))))
        at (fn [i] (format "%.2f" (nth samples i)))]
    (println (format "%-44s #1 %s  #10 %s  #50 %s  #100 %s  #400 %s ms"
                     label (at 0) (at 9) (at 49) (at 99) (at 399)))))

(defn -main [& _]
  (println "JVM" (System/getProperty "java.version") (System/getProperty "java.vm.name"))
  (let [engine (Engine/create)
        _ (println "Truffle runtime:" (.getImplementationName engine))
        t0 (now-ms)
        ctx (context engine)
        _ (println (format "context + bundle eval: %.0f ms" (- (now-ms) t0)))
        t1 (now-ms)
        ctx2 (context engine)
        _ (println (format "second context (shared engine): %.0f ms" (- (now-ms) t1)))
        {:keys [apply-steps load apply-cached doc-json]} (authority ctx)]

    (println "\n== correctness ==")
    (doseq [n [10 2000]]
      (let [out (apply-steps (fixture (str "doc-" n ".json")) (fixture (str "steps-" n ".json")))]
        (println (str "doc-" n " stateless matches Node:")
                 (= out (str "{\"ok\":true,\"doc\":" (fixture (str "result-" n ".json")) "}")))))
    (load "d" 0 (fixture "doc-10.json"))
    (println "cached apply:" (apply-cached "d" 0 (fixture "steps-10.json"))
             "| doc matches:" (= (doc-json "d") (fixture "result-10.json"))
             "| stale version:" (apply-cached "d" 0 (fixture "steps-10.json")))
    (let [bad (-> (fixture "bad.json")
                  (clojure.string/replace #"^\{|\}$" ""))]
      ;; Reuse JS to split the fixture map; keeps this file free of a JSON lib.
      (let [entries (.eval ctx "js" (str "Object.entries(" (fixture "bad.json") ").map(([k,v])=>[k,JSON.stringify(v)])"))]
        (doseq [i (range (.getArraySize entries))
                :let [e (.getArrayElement entries i)
                      k (.asString (.getArrayElement e 0))
                      steps (.asString (.getArrayElement e 1))
                      out (apply-steps (fixture "doc-10.json") steps)]]
          (println (format "bad %-20s %s" k (if (> (count out) 120) (str (subs out 0 117) "...") out))))))

    (println "\n== warm-up (fresh context, 2000-paragraph doc, stateless) ==")
    (let [{fresh :apply-steps} (authority ctx2)
          doc (fixture "doc-2000.json") steps (fixture "steps-2000.json")]
      (warm-curve "applySteps 50 steps / 259 KB doc" #(fresh doc steps)))

    (println "\n== steady state ==")
    (doseq [n [10 2000]]
      (let [doc (fixture (str "doc-" n ".json")) steps (fixture (str "steps-" n ".json"))
            reps (if (= n 10) 2000 200)]
        (bench (str "applySteps stateless " n "p") reps #(apply-steps doc steps))
        (bench (str "load (parse doc) " n "p") reps #(load "c" 0 doc))
        (bench (str "load + applyCached " n "p") reps #(do (load "c" 0 doc) (apply-cached "c" 0 steps)))))
    ;; The realistic case: one keystroke batch against a cached big doc.
    (let [doc (fixture "doc-2000.json")
          one (str "[" (-> (.eval ctx "js" (str "JSON.stringify(" (fixture "steps-2000.json") "[0])")) .asString) "]")]
      (load "k" 0 doc)
      (let [v (atom 0)]
        ;; Re-inserting the same char at the same pos is valid on every version.
        (bench "applyCached 1 step, cached 2000p doc" 5000
               #(let [r (apply-cached "k" @v one)] (swap! v inc) r))))

    (println "\n== threading ==")
    (let [doc (fixture "doc-10.json") steps (fixture "steps-10.json")
          pool (Executors/newFixedThreadPool 4)
          futs (doall (for [_ (range 4)] (.submit pool ^Callable #(try (apply-steps doc steps) :ok
                                                                     (catch Exception e (.getMessage e))))))]
      (println "4 threads, one context:" (frequencies (map #(.get ^Future %) futs)))
      (.shutdown pool))
    (let [pool (Executors/newFixedThreadPool 4)
          doc (fixture "doc-2000.json") steps (fixture "steps-2000.json")
          ctxs (vec (repeatedly 4 #(context engine)))
          _ (doseq [c ctxs] (dotimes [_ 50] ((:apply-steps (authority c)) doc steps)))
          t (now-ms)
          futs (doall (for [c ctxs] (.submit pool ^Callable #(let [f (:apply-steps (authority c))] (dotimes [_ 50] (f doc steps)) :ok))))]
      (run! #(.get ^Future %) futs)
      (println (format "4 contexts × 50 stateless 2000p batches in parallel: %.0f ms total" (- (now-ms) t)))
      (.shutdown pool)
      (run! #(.close ^Context %) ctxs))
    (println (format "\nheap used: %d MB" (quot (- (.totalMemory (Runtime/getRuntime)) (.freeMemory (Runtime/getRuntime))) 1048576)))
    (.close ctx) (.close ctx2) (.close engine)
    (shutdown-agents)))
