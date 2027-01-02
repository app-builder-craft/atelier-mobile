require 'tmpdir'
require 'yaml'

Encoding.default_external = Encoding::UTF_8
jobs = YAML.safe_load(File.read(ARGV.fetch(0)), aliases: true).fetch('jobs')
Dir.chdir(File.expand_path('../..', __dir__))
verify = jobs.fetch('verify')
obligatoires = jobs.keys - %w[verify livrer]
raise 'Tâches attendues' unless (%w[coque moteur android dessiner] - obligatoires).empty?
consommateurs = obligatoires - ['publication']

# Un programme d’essai compte s’il est nommé par verify.yml, ou par un autre programme joué.
def nomme?(texte, essai, depuis = nil)
  code = texte.lines.reject { |ligne| ligne.lstrip.start_with?('#') }.join
  noms = [essai.split('/').last(2).join('/')]
  # Dans le même dossier, le nom suffit. Python importe un module sans son « .py ».
  if depuis && File.dirname(depuis) == File.dirname(essai)
    noms << File.basename(essai)
    return true if code.match?(/^.*\b(?:from|import|unittest)\b.*\b#{Regexp.escape(File.basename(essai, '.*'))}\b/)
  end
  noms.any? { |nom| code.match?(/(?<![\w-])#{Regexp.escape(nom)}(?![\w.-])/) }
end

essais = Dir.glob('essais/**/*').select do |chemin|
  File.file?(chemin) && (File.executable?(chemin) || chemin.match?(/\.(py|rb|pl)\z/))
end
etapes = ->(job) { job.fetch('steps').reject { |s| s['if'] || s['continue-on-error'] } }
commandes = obligatoires.flat_map do |nom|
  job = jobs.fetch(nom)
  job['if'] || job['continue-on-error'] ? [] : etapes.call(job).map { |s| s.fetch('run', '') }
end.join("\n")
joues = essais.select { |essai| nomme?(commandes, essai) }
joues.each do |depuis|
  joues.concat((essais - joues).select { |essai| nomme?(File.read(depuis), essai, depuis) })
end
# Le programme principal d’un dossier est appelé directement : un autre peut citer son nom sans le jouer.
principaux = essais.grep(%r{\Aessais/[^/]+/verifier[^.]*\z})
orphelins = (essais - joues) | principaux.reject { |essai| nomme?(commandes, essai) }
raise "Essais sans appel dans verify.yml : #{orphelins.join(', ')}" unless orphelins.empty?

raise 'Dépôt Ivy obligatoire' unless consommateurs.all? do |nom|
  jobs.fetch(nom).fetch('needs') == 'publication'
end
duree_essais = consommateurs.map { |nom| jobs.fetch(nom).fetch('timeout-minutes') }.max
duree_publication = jobs.fetch('publication').fetch('timeout-minutes')
if duree_publication + duree_essais + verify.fetch('timeout-minutes') > 30
  raise 'Trente minutes pour la construction des pièces, les essais et verify'
end
raise 'Tâche verify obligatoire' unless verify.fetch('name') == 'verify' &&
  verify.fetch('needs').sort == obligatoires.sort && verify.fetch('if') == '${{ always() }}'
etape = verify.fetch('steps').last
env = etape.fetch('env')
obligatoires.each { |nom| raise "Résultat #{nom} ignoré" unless env[nom.upcase] == "${{ needs.#{nom}.result }}" }
script = etape.fetch('run')
verts = env.transform_values { 'success' }
raise 'Tous les contrôles réussissent' unless system(verts, 'bash', '-e', '-c', script, out: File::NULL)

def detecte(script, verts)
  verts.keys.all? do |nom|
    %w[failure cancelled skipped].all? do |statut|
      !system(verts.merge(nom => statut), 'bash', '-e', '-c', script, out: File::NULL)
    end
  end
end

raise 'Un résultat non réussi passe' unless detecte(script, verts)
verts.each_key do |nom|
  sabotage = script.sub(%Q("$#{nom}" == success), 'true')
  raise "Sabotage #{nom} non détecté" if detecte(sabotage, verts)
end

android = jobs.fetch('android')
raise 'Quinze minutes pour chaque téléphone' if android.fetch('timeout-minutes') > 15
strategie = android.fetch('strategy')
raise 'Deux versions Android indépendantes requises' unless strategie.fetch('fail-fast') == false &&
  strategie.fetch('matrix').fetch('api').sort == %w[30 37.2]
essai = android.fetch('steps').find { |etape| etape['id'] == 'parcours' }
raise 'Le parcours Android doit être obligatoire' if android['continue-on-error'] ||
  !essai || essai.key?('if') || essai['continue-on-error'] ||
  !essai.fetch('run').include?('./essais/android/verifier')
Dir.mktmpdir do |repertoire|
  Dir.chdir(repertoire) do
    Dir.mkdir('essais')
    Dir.mkdir('essais/android')
    File.write('essais/android/verifier', <<~BASH)
      #!/usr/bin/env bash
      echo appel >> appels
      while (( $# )); do
        if [[ $1 == --temoin-interface && $TEMOIN == presente ]]; then
          printf '%s\n' 'accueilApresRecreation' > "$2"
          break
        fi
        shift
      done
      exit "$STATUT"
    BASH
    File.chmod(0o755, 'essais/android/verifier')
    controle = <<~BASH + essai.fetch('run')
      date() { printf '%s\\n' "$HORLOGE_TEMOIN"; }
      timeout() { shift 3; "$@"; }
    BASH
    environnement = {
      'RUNNER_TEMP' => repertoire,
      'HORLOGE_TEMOIN' => '2000000000',
      'FIN_PARCOURS_ANDROID' => '2000000060',
      'TEMOIN' => 'presente',
    }
    %w[0 1].each do |statut|
      resultat = system(environnement.merge('STATUT' => statut),
                        'bash', '-eo', 'pipefail', '-c', controle)
      raise 'Le workflow ignore le résultat du parcours Android' unless resultat == (statut == '0')
    end
    if system(environnement.merge('FIN_PARCOURS_ANDROID' => '0', 'STATUT' => '0'),
              'bash', '-eo', 'pipefail', '-c', controle, out: File::NULL, err: File::NULL)
      raise 'Un parcours sans temps restant passe'
    end
    saute = environnement.merge('STATUT' => '0', 'TEMOIN' => 'sautee')
    jouer = ->(env, commande) { system(env, 'bash', '-eo', 'pipefail', '-c', commande, out: File::NULL) }
    raise 'Un témoin Compose sauté passe' if jouer.call(saute, controle)
    sabotage = controle.sub('test -s "$temoin"', 'true')
    raise 'Sabotage du témoin Compose non détecté' unless jouer.call(saute, sabotage)
    sans_temoin = controle.sub('--temoin-interface "$temoin"', '')
    raise 'L’option du témoin Compose est facultative en CI' if jouer.call(environnement.merge('STATUT' => '0'), sans_temoin)
    raise 'Le parcours est sauté ou rejoué par le workflow' unless File.readlines('appels').size == 5
  end
end
puts 'VERT verify et matrice Android, sabotages détectés'
